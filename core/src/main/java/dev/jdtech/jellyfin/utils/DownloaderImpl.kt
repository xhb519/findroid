package dev.jdtech.jellyfin.utils

import android.app.DownloadManager
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.os.StatFs
import android.text.format.Formatter
import androidx.core.net.toUri
import androidx.work.BackoffPolicy
import androidx.work.Data
import androidx.work.ExistingWorkPolicy
import androidx.work.OutOfQuotaPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.workDataOf
import dev.jdtech.jellyfin.core.R as CoreR
import dev.jdtech.jellyfin.database.ServerDatabaseDao
import dev.jdtech.jellyfin.models.FindroidEpisode
import dev.jdtech.jellyfin.models.FindroidItem
import dev.jdtech.jellyfin.models.FindroidMovie
import dev.jdtech.jellyfin.models.FindroidSource
import dev.jdtech.jellyfin.models.FindroidSources
import dev.jdtech.jellyfin.models.FindroidTrickplayInfo
import dev.jdtech.jellyfin.models.UiText
import dev.jdtech.jellyfin.models.toFindroidEpisode
import dev.jdtech.jellyfin.models.toFindroidEpisodeDto
import dev.jdtech.jellyfin.models.toFindroidMediaStreamDto
import dev.jdtech.jellyfin.models.toFindroidMovie
import dev.jdtech.jellyfin.models.toFindroidMovieDto
import dev.jdtech.jellyfin.models.toFindroidSeasonDto
import dev.jdtech.jellyfin.models.toFindroidSegmentsDto
import dev.jdtech.jellyfin.models.toFindroidShowDto
import dev.jdtech.jellyfin.models.toFindroidSource
import dev.jdtech.jellyfin.models.toFindroidSourceDto
import dev.jdtech.jellyfin.models.toFindroidTrickplayInfoDto
import dev.jdtech.jellyfin.models.toFindroidUserDataDto
import dev.jdtech.jellyfin.repository.JellyfinRepository
import dev.jdtech.jellyfin.settings.domain.AppPreferences
import dev.jdtech.jellyfin.work.ImagesDownloaderWorker
import java.io.File
import java.util.UUID
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import kotlin.Exception
import kotlin.math.ceil
import kotlinx.coroutines.coroutineScope
import timber.log.Timber

class DownloaderImpl(
    private val context: Context,
    private val database: ServerDatabaseDao,
    private val jellyfinRepository: JellyfinRepository,
    private val appPreferences: AppPreferences,
    private val workManager: WorkManager,
) : Downloader {
    private val downloadManager = context.getSystemService(DownloadManager::class.java)

    // Ids the user explicitly stopped. WorkManager keeps cancelled work rows for
    // a while, and a just-cancelled worker can briefly still report RUNNING/
    // FAILED; remembering the id makes such tasks vanish from the queue at once.
    private val cancelledDownloadIds = java.util.concurrent.ConcurrentHashMap.newKeySet<Long>()

    // TODO: We should probably move most (if not all) code to a worker.
    //  At this moment it is possible that some things are not downloaded due to the user leaving
    //  the current screen
    override suspend fun downloadItem(
        item: FindroidItem,
        sourceId: String,
        storageIndex: Int,
    ): Pair<Long, UiText?> = coroutineScope {
        try {
            val source =
                jellyfinRepository.getMediaSources(item.id, true).first { it.id == sourceId }
            val segments = jellyfinRepository.getSegments(item.id)
            val trickplayInfo =
                if (item is FindroidSources) {
                    item.trickplayInfo?.get(sourceId)
                } else {
                    null
                }
            val storageLocation = context.getExternalFilesDirs(null)[storageIndex]
            if (
                storageLocation == null ||
                    Environment.getExternalStorageState(storageLocation) !=
                        Environment.MEDIA_MOUNTED
            ) {
                return@coroutineScope Pair(
                    -1,
                    UiText.StringResource(CoreR.string.storage_unavailable),
                )
            }
            val path =
                Uri.fromFile(File(storageLocation, "downloads/${item.id}.${source.id}.download"))
            val stats = StatFs(storageLocation.path)
            if (stats.availableBytes < source.size) {
                return@coroutineScope Pair(
                    -1,
                    UiText.StringResource(
                        CoreR.string.not_enough_storage,
                        Formatter.formatFileSize(context, source.size),
                        Formatter.formatFileSize(context, stats.availableBytes),
                    ),
                )
            }
            // Final path is the ".download" file (isDownloading() checks this suffix);
            // the worker writes to a ".part" temp file and finalizes on completion.
            val finalPath = path.path.orEmpty()
            val downloadId = downloadIdFor(source.id)
            val workName = idToWorkName(downloadId)
            // A fresh enqueue of this id means a brand-new download request.
            // Clear any stale "user cancelled" mark from a previous run so the
            // new task shows up in the queue immediately.
            cancelledDownloadIds.remove(downloadId)

            val request =
                OneTimeWorkRequestBuilder<FileDownloadWorker>()
                    .setInputData(
                        workDataOf(
                            FileDownloadWorker.KEY_URL to source.path,
                            FileDownloadWorker.KEY_FINAL_PATH to finalPath,
                            FileDownloadWorker.KEY_TITLE to item.name,
                            FileDownloadWorker.KEY_SOURCE_ID to source.id,
                        ),
                    )
                    .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
                    .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 10, TimeUnit.SECONDS)
                    .addTag(TAG_DOWNLOAD)
                    .addTag(titleTag(item.name))
                    .addTag(nextOrderTag())
                    .addTag(dlidTag(downloadId))
                    .addTag("$TAG_URL_PREFIX${source.path}")
                    .addTag("$TAG_PATH_PREFIX$finalPath")
                    .addTag("$TAG_SOURCE_PREFIX${source.id}")
                    .build()
            workManager.enqueueUniqueWork(workName, ExistingWorkPolicy.REPLACE, request)

            when (item) {
                is FindroidMovie -> {
                    database.insertMovie(
                        item.toFindroidMovieDto(
                            appPreferences.getValue(appPreferences.currentServer),
                        ),
                    )
                }
                is FindroidEpisode -> {
                    val show = jellyfinRepository.getShow(item.seriesId)
                    database.insertShow(
                        show.toFindroidShowDto(
                            appPreferences.getValue(appPreferences.currentServer),
                        ),
                    )
                    val season = jellyfinRepository.getSeason(item.seasonId)
                    database.insertSeason(season.toFindroidSeasonDto())
                    database.insertEpisode(
                        item.toFindroidEpisodeDto(
                            appPreferences.getValue(appPreferences.currentServer),
                        ),
                    )

                    startImagesDownloader(show)
                    startImagesDownloader(season)
                }
            }

            val sourceDto = source.toFindroidSourceDto(item.id, path.path.orEmpty())

            database.insertSource(sourceDto.copy(downloadId = downloadId))
            database.insertUserData(item.toFindroidUserDataDto(jellyfinRepository.getUserId()))

            downloadExternalMediaStreams(item, source, storageIndex)

            segments.forEach { database.insertSegment(it.toFindroidSegmentsDto(item.id)) }

            if (trickplayInfo != null) {
                downloadTrickplayData(item.id, sourceId, trickplayInfo)
            }

            startImagesDownloader(item)
            return@coroutineScope Pair(downloadId, null)
        } catch (e: Exception) {
            try {
                val source = jellyfinRepository.getMediaSources(item.id).first { it.id == sourceId }
                deleteItem(item, source)
            } catch (_: Exception) {}
            Timber.e(e)
            return@coroutineScope Pair(
                -1,
                if (e.message != null) UiText.DynamicString(e.message!!)
                else UiText.StringResource(CoreR.string.unknown_error),
            )
        }
    }

    override suspend fun cancelDownload(item: FindroidItem, downloadId: Long) {
        val source =
            database.getSourceByDownloadId(downloadId)?.toFindroidSource(database) ?: return
        // Remember the id so the queue drops this task immediately, then cancel
        // the WorkManager job and any in-flight .part file.
        cancelledDownloadIds.add(downloadId)
        workManager.cancelUniqueWork(idToWorkName(downloadId))
        val partFile = File(source.path + FileDownloadWorker.PART_SUFFIX)
        if (partFile.exists()) partFile.delete()
        deleteItem(item, source)
    }

    override suspend fun cancelDownloadByWorkId(workId: String) {
        val info =
            try {
                workManager.getWorkInfoById(UUID.fromString(workId)).get()
            } catch (e: Exception) {
                Timber.w(e, "Cannot resolve work $workId")
                null
            } ?: return
        val downloadId =
            info.tags.firstOrNull { it.startsWith(TAG_DLID_PREFIX) }
                ?.removePrefix(TAG_DLID_PREFIX)
                ?.toLongOrNull() ?: return
        cleanupCancelledDownload(downloadId)
    }

    override suspend fun cancelAllDownloads() {
        val infos = workManager.getWorkInfosByTag(TAG_DOWNLOAD).get()
        // Only cancel what is actually in the queue. Completed downloads have
        // lingering SUCCEEDED work rows; touching them would delete finished
        // files and their database entries. Use the exact same predicate as the
        // queue UI so "cancel all" matches what the user sees.
        val activeInfos = infos.filter { isActiveDownload(it) }
        // De-dupe: one item can have a video work + several external-stream works.
        val ids =
            activeInfos.mapNotNull { info ->
                info.tags.firstOrNull { it.startsWith(TAG_DLID_PREFIX) }
                    ?.removePrefix(TAG_DLID_PREFIX)
                    ?.toLongOrNull()
            }.distinct()
        for (id in ids) cleanupCancelledDownload(id)
        // Catch any legacy active work without our dlid tag: cancel it but do
        // NOT touch finished downloads.
        for (info in activeInfos) {
            val hasDlid =
                info.tags.any { it.startsWith(TAG_DLID_PREFIX) }
            if (!hasDlid) workManager.cancelWorkById(info.id)
        }
    }

    /**
     * Re-enqueue a failed task using the original URL/path and its existing
     * .part file, so the retry resumes instead of starting from zero. The task
     * goes to the end of the queue like a newly added download.
     */
    override suspend fun retryDownloadByWorkId(workId: String): Boolean {
        val info =
            try {
                workManager.getWorkInfoById(UUID.fromString(workId)).get()
            } catch (e: Exception) {
                Timber.w(e, "Cannot resolve work $workId")
                null
            } ?: return false
        if (info.state != WorkInfo.State.FAILED) return false

        val url = info.tagValue(TAG_URL_PREFIX)
        val finalPath = info.tagValue(TAG_PATH_PREFIX)
        if (url.isNullOrBlank() || finalPath.isNullOrBlank()) {
            Timber.w("Cannot retry work $workId: missing url/path tags")
            return false
        }

        val title = info.tagValue(TAG_TITLE_PREFIX) ?: "Download"
        val sourceId = info.tagValue(TAG_SOURCE_PREFIX)
        val mediaStreamId = info.tagValue(TAG_STREAM_PREFIX)
        val dlid =
            info.tagValue(TAG_DLID_PREFIX)?.toLongOrNull()
                ?: workId.hashCode().toLong()
        // A failed task is not a user cancellation; make sure no stale marker
        // hides it when it is re-enqueued.
        cancelledDownloadIds.remove(dlid)

        val inputBuilder =
            Data.Builder()
                .putString(FileDownloadWorker.KEY_URL, url)
                .putString(FileDownloadWorker.KEY_FINAL_PATH, finalPath)
                .putString(FileDownloadWorker.KEY_TITLE, title)
        sourceId?.let { inputBuilder.putString(FileDownloadWorker.KEY_SOURCE_ID, it) }
        mediaStreamId?.let { inputBuilder.putString(FileDownloadWorker.KEY_MEDIA_STREAM_ID, it) }
        val authToken = info.tagValue(TAG_TOKEN_PREFIX)
        authToken?.let { inputBuilder.putString(FileDownloadWorker.KEY_AUTH_TOKEN, it) }

        val request =
            OneTimeWorkRequestBuilder<FileDownloadWorker>()
                .setInputData(inputBuilder.build())
                .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 10, TimeUnit.SECONDS)
                .addTag(TAG_DOWNLOAD)
                .addTag(titleTag(title))
                .addTag(nextOrderTag())
                .addTag(dlidTag(dlid))
                .addTag("$TAG_URL_PREFIX$url")
                .addTag("$TAG_PATH_PREFIX$finalPath")
                .let { builder ->
                    sourceId?.let { builder.addTag("$TAG_SOURCE_PREFIX$it") }
                    mediaStreamId?.let { builder.addTag("$TAG_STREAM_PREFIX$it") }
                    authToken?.let { builder.addTag("$TAG_TOKEN_PREFIX$it") }
                    builder
                }
                .build()
        workManager.enqueueUniqueWork(idToWorkName(dlid), ExistingWorkPolicy.REPLACE, request)
        Timber.d("Retrying failed download $dlid (from work $workId)")
        return true
    }

    /**
     * Cancel one download by its stable downloadId and remove all DB/file state
     * so the item does not linger in a half-downloaded state. Works for both the
     * main video source and external media streams (subtitles).
     */
    private suspend fun cleanupCancelledDownload(downloadId: Long) {
        val source = database.getSourceByDownloadId(downloadId)
        if (source != null) {
            // Main video source: reuse the existing cascade which also removes
            // the movie/episode from the downloads list.
            val item =
                try {
                    val movie =
                        try {
                            database.getMovie(source.itemId)
                        } catch (_: Exception) {
                            null
                        }
                    val episode =
                        try {
                            database.getEpisode(source.itemId)
                        } catch (_: Exception) {
                            null
                        }
                    when {
                        movie != null -> movie.toFindroidMovie(database, jellyfinRepository.getUserId())
                        episode != null -> episode.toFindroidEpisode(database, jellyfinRepository.getUserId())
                        else -> null
                    }
                } catch (e: Exception) {
                    Timber.w(e, "Cannot reconstruct item for cancelled download $downloadId")
                    null
                }
            if (item != null) {
                cancelDownload(item, downloadId)
                return
            }
        }

        // External media stream (subtitle) or a source whose parent item is gone:
        // just cancel the work, drop its files and clear the downloadId in the DB.
        val stream = database.getMediaStreamByDownloadId(downloadId)
        cancelledDownloadIds.add(downloadId)
        workManager.cancelUniqueWork(idToWorkName(downloadId))
        if (source != null) {
            val partFile = File(source.path + FileDownloadWorker.PART_SUFFIX)
            if (partFile.exists()) partFile.delete()
            File(source.path).delete()
            database.deleteSource(source.id)
        } else if (stream != null) {
            val partFile = File(stream.path + FileDownloadWorker.PART_SUFFIX)
            if (partFile.exists()) partFile.delete()
            File(stream.path).delete()
            database.deleteMediaStream(stream.id)
        }
    }

    override suspend fun deleteItem(item: FindroidItem, source: FindroidSource) {
        when (item) {
            is FindroidMovie -> {
                database.deleteMovie(item.id)
            }
            is FindroidEpisode -> {
                database.deleteEpisode(item.id)
                val remainingEpisodes = database.getEpisodesBySeasonId(item.seasonId)
                if (remainingEpisodes.isEmpty()) {
                    database.deleteSeason(item.seasonId)
                    database.deleteUserData(item.seasonId)
                    File(context.filesDir, "trickplay/${item.seasonId}").deleteRecursively()
                    File(context.filesDir, "images/${item.seasonId}").deleteRecursively()
                    val remainingSeasons = database.getSeasonsByShowId(item.seriesId)
                    if (remainingSeasons.isEmpty()) {
                        database.deleteShow(item.seriesId)
                        database.deleteUserData(item.seriesId)
                        File(context.filesDir, "trickplay/${item.seriesId}").deleteRecursively()
                        File(context.filesDir, "images/${item.seriesId}").deleteRecursively()
                    }
                }
            }
        }

        database.deleteSource(source.id)
        File(source.path).delete()

        val mediaStreams = database.getMediaStreamsBySourceId(source.id)
        for (mediaStream in mediaStreams) {
            File(mediaStream.path).delete()
        }
        database.deleteMediaStreamsBySourceId(source.id)

        database.deleteUserData(item.id)

        File(context.filesDir, "trickplay/${item.id}").deleteRecursively()
        File(context.filesDir, "images/${item.id}").deleteRecursively()
    }

    override suspend fun getProgress(downloadId: Long?): Pair<Int, Int> {
        var downloadStatus = -1
        var progress = -1
        if (downloadId == null) {
            return Pair(downloadStatus, progress)
        }
        // Map our work name back to a WorkManager job and translate its state to
        // the DownloadManager status constants the UI already understands.
        val workName = idToWorkName(downloadId)
        val workInfos =
            workManager.getWorkInfosForUniqueWork(workName).get()
        val info = workInfos.firstOrNull()
        if (info == null) {
            // No work record: either finished long ago or cancelled.
            return Pair(DownloadManager.STATUS_FAILED, -1)
        }
        downloadStatus =
            when (info.state) {
                WorkInfo.State.ENQUEUED -> DownloadManager.STATUS_PENDING
                WorkInfo.State.BLOCKED -> DownloadManager.STATUS_PENDING
                WorkInfo.State.RUNNING -> DownloadManager.STATUS_RUNNING
                WorkInfo.State.SUCCEEDED -> DownloadManager.STATUS_SUCCESSFUL
                WorkInfo.State.FAILED, WorkInfo.State.CANCELLED -> DownloadManager.STATUS_FAILED
            }
        val downloaded = info.progress.getLong(FileDownloadWorker.KEY_DOWNLOADED, -1L)
        val total = info.progress.getLong(FileDownloadWorker.KEY_TOTAL, -1L)
        progress =
            when {
                info.state == WorkInfo.State.SUCCEEDED -> 100
                downloaded >= 0 && total > 0 -> downloaded.times(100).div(total).toInt()
                else -> -1
            }
        return Pair(downloadStatus, progress)
    }

    /**
     * A work item is an "active queue task" only if it is still pending/running/
     * failed and was not completed or cancelled by the user. Both the queue UI
     * and "cancel all" must use this same rule so we never touch finished
     * downloads (whose work rows linger in WorkManager after completion).
     */
    private fun isActiveDownload(info: WorkInfo): Boolean {
        if (
            info.state == WorkInfo.State.SUCCEEDED ||
            info.state == WorkInfo.State.CANCELLED
        ) {
            return false
        }
        val dlid =
            info.tags.firstOrNull { it.startsWith(TAG_DLID_PREFIX) }
                ?.removePrefix(TAG_DLID_PREFIX)
                ?.toLongOrNull()
        // A just-cancelled worker may still briefly report RUNNING/ENQUEUED/
        // FAILED before WorkManager persists CANCELLED.
        return dlid == null || !cancelledDownloadIds.contains(dlid)
    }

    override suspend fun getDownloadQueue(): List<DownloadTaskInfo> {
        val workInfos = workManager.getWorkInfosByTag(TAG_DOWNLOAD).get()
        val result = mutableListOf<DownloadTaskInfo>()
        for (info in workInfos) {
            if (!isActiveDownload(info)) continue
            // External streams (subtitles/danmaku) are downloaded as separate
            // workers but are tightly coupled to their parent video. Showing
            // them as standalone queue rows is confusing (and their failures
            // look like broken downloads), so hide them from the queue.
            // Use the database downloadId -> mediastreams association in addition
            // to the tag: legacy failed tasks created before TAG_STREAM_PREFIX
            // was introduced have no such tag but are still external streams.
            val dlid =
                info.tags.firstOrNull { it.startsWith(TAG_DLID_PREFIX) }
                    ?.removePrefix(TAG_DLID_PREFIX)
                    ?.toLongOrNull()
            val isExternalStream =
                info.tags.any { it.startsWith(TAG_STREAM_PREFIX) } ||
                    (
                        dlid != null &&
                            try {
                                database.getMediaStreamByDownloadId(dlid) != null
                            } catch (e: Exception) {
                                false
                            }
                        )
            if (isExternalStream) continue
            // Legacy FAILED tasks created before retry metadata (url/path tags)
            // was introduced can never be retried and would sit in the queue as
            // dead rows. Hide them and prune them from WorkManager so the queue
            // stays clean. Genuine new failures always carry these tags.
            if (
                info.state == WorkInfo.State.FAILED &&
                (
                    info.tags.none { it.startsWith(TAG_URL_PREFIX) } ||
                        info.tags.none { it.startsWith(TAG_PATH_PREFIX) }
                )
            ) {
                workManager.cancelWorkById(info.id)
                continue
            }

            val status = mapWorkStateToStatus(info.state)
            val title =
                info.tags.firstOrNull { it.startsWith(TAG_TITLE_PREFIX) }
                    ?.removePrefix(TAG_TITLE_PREFIX) ?: "Download"
            val order =
                info.tags.firstOrNull { it.startsWith(TAG_ORDER_PREFIX) }
                    ?.removePrefix(TAG_ORDER_PREFIX)
                    ?.toLongOrNull() ?: Long.MAX_VALUE
            val downloaded = info.progress.getLong(FileDownloadWorker.KEY_DOWNLOADED, -1L)
            val total = info.progress.getLong(FileDownloadWorker.KEY_TOTAL, -1L)
            val speed = info.progress.getLong(FileDownloadWorker.KEY_SPEED, 0L)
            val progress =
                if (downloaded >= 0 && total > 0) {
                    downloaded.times(100).div(total).toInt().coerceIn(0, 100)
                } else {
                    0
                }
            result.add(
                DownloadTaskInfo(
                    workId = info.id.toString(),
                    title = title,
                    status = status,
                    progress = progress,
                    downloadedBytes = downloaded.coerceAtLeast(0),
                    totalBytes = total.coerceAtLeast(0),
                    speedBytesPerSec = speed.coerceAtLeast(0),
                    order = order,
                ),
            )
        }
        // Oldest-added first (FIFO). Items with no order tag (legacy work)
        // fall to the bottom via their Long.MAX_VALUE order.
        return result.sortedBy { it.order }
    }

    private fun mapWorkStateToStatus(state: WorkInfo.State): Int =
        when (state) {
            WorkInfo.State.ENQUEUED, WorkInfo.State.BLOCKED -> DownloadManager.STATUS_PENDING
            WorkInfo.State.RUNNING -> DownloadManager.STATUS_RUNNING
            WorkInfo.State.SUCCEEDED -> DownloadManager.STATUS_SUCCESSFUL
            WorkInfo.State.FAILED, WorkInfo.State.CANCELLED -> DownloadManager.STATUS_FAILED
        }

    /**
     * Current server user's access token, needed to authenticate hand-built
     * external stream URLs (subtitles/danmaku). The main video URL is generated
     * by the SDK and already carries auth.
     */
    private suspend fun currentAuthToken(): String? =
        try {
            val serverId = appPreferences.getValue(appPreferences.currentServer)
            serverId?.let { database.getServerCurrentUser(it)?.accessToken }
        } catch (e: Exception) {
            Timber.w(e, "Cannot read Jellyfin access token for external streams")
            null
        }

    private suspend fun downloadExternalMediaStreams(
        item: FindroidItem,
        source: FindroidSource,
        storageIndex: Int = 0,
    ) {
        val storageLocation = context.getExternalFilesDirs(null)[storageIndex]
        val authToken = currentAuthToken()
        for (mediaStream in source.mediaStreams.filter { it.isExternal }) {
            val id = UUID.randomUUID()
            val streamPath =
                Uri.fromFile(
                    File(storageLocation, "downloads/${item.id}.${source.id}.$id.download"),
                )
            val streamFinalPath = streamPath.path.orEmpty()
            database.insertMediaStream(
                mediaStream.toFindroidMediaStreamDto(id, source.id, streamFinalPath),
            )
            val downloadId = downloadIdFor(id.toString())
            val workName = idToWorkName(downloadId)
            cancelledDownloadIds.remove(downloadId)
            val request =
                OneTimeWorkRequestBuilder<FileDownloadWorker>()
                    .setInputData(
                        workDataOf(
                            FileDownloadWorker.KEY_URL to mediaStream.path,
                            FileDownloadWorker.KEY_FINAL_PATH to streamFinalPath,
                            FileDownloadWorker.KEY_TITLE to mediaStream.title,
                            FileDownloadWorker.KEY_MEDIA_STREAM_ID to id.toString(),
                            FileDownloadWorker.KEY_AUTH_TOKEN to authToken,
                        ),
                    )
                    .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
                    .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 10, TimeUnit.SECONDS)
                    .addTag(TAG_DOWNLOAD)
                    .addTag(titleTag(mediaStream.title))
                    .addTag(nextOrderTag())
                    .addTag(dlidTag(downloadId))
                    .addTag("$TAG_URL_PREFIX${mediaStream.path}")
                    .addTag("$TAG_PATH_PREFIX$streamFinalPath")
                    .addTag("$TAG_STREAM_PREFIX$id")
                    .let { builder ->
                        if (!authToken.isNullOrBlank()) {
                            builder.addTag("$TAG_TOKEN_PREFIX$authToken")
                        } else {
                            builder
                        }
                    }
                    .build()
            workManager.enqueueUniqueWork(workName, ExistingWorkPolicy.REPLACE, request)
            database.setMediaStreamDownloadId(id, downloadId)
        }
    }

    private suspend fun downloadTrickplayData(
        itemId: UUID,
        sourceId: String,
        trickplayInfo: FindroidTrickplayInfo,
    ) {
        val maxIndex =
            ceil(
                    trickplayInfo.thumbnailCount
                        .toDouble()
                        .div(trickplayInfo.tileWidth * trickplayInfo.tileHeight),
                )
                .toInt()
        val byteArrays = mutableListOf<ByteArray>()
        for (i in 0..maxIndex) {
            jellyfinRepository.getTrickplayData(itemId, trickplayInfo.width, i)?.let { byteArray ->
                byteArrays.add(byteArray)
            }
        }
        saveTrickplayData(itemId, sourceId, trickplayInfo, byteArrays)
    }

    private suspend fun saveTrickplayData(
        itemId: UUID,
        sourceId: String,
        trickplayInfo: FindroidTrickplayInfo,
        byteArrays: List<ByteArray>,
    ) {
        val basePath = "trickplay/$itemId/$sourceId"
        database.insertTrickplayInfo(trickplayInfo.toFindroidTrickplayInfoDto(sourceId))
        File(context.filesDir, basePath).mkdirs()
        for ((i, byteArray) in byteArrays.withIndex()) {
            val file = File(context.filesDir, "$basePath/$i")
            file.writeBytes(byteArray)
        }
    }

    private fun startImagesDownloader(item: FindroidItem) {
        val downloadImagesRequest =
            OneTimeWorkRequestBuilder<ImagesDownloaderWorker>()
                .setInputData(workDataOf(ImagesDownloaderWorker.KEY_ITEM_ID to item.id.toString()))
                .build()

        workManager.enqueue(downloadImagesRequest)
    }

    companion object {
        private const val TAG_DOWNLOAD = "findroid_file_download"
        private const val TAG_TITLE_PREFIX = "findroid_title_"
        private const val TAG_ORDER_PREFIX = "findroid_order_"
        private const val TAG_DLID_PREFIX = "findroid_dlid_"
        // WorkInfo does not expose inputData in this WorkManager version, so the
        // values needed to rebuild a failed request are also carried as tags.
        private const val TAG_URL_PREFIX = "findroid_url_"
        private const val TAG_PATH_PREFIX = "findroid_path_"
        private const val TAG_SOURCE_PREFIX = "findroid_source_"
        private const val TAG_STREAM_PREFIX = "findroid_stream_"
        private const val TAG_TOKEN_PREFIX = "findroid_token_"

        private fun titleTag(title: String): String = "$TAG_TITLE_PREFIX$title"
        private fun dlidTag(downloadId: Long): String = "$TAG_DLID_PREFIX$downloadId"
        private fun WorkInfo.tagValue(prefix: String): String? =
            tags.firstOrNull { it.startsWith(prefix) }?.removePrefix(prefix)

        // Starts from wall-clock time so ordering survives process restarts,
        // and increments per enqueue so items added in the same millisecond
        // still keep a strict first-in-first-out order.
        private val orderSequence = AtomicLong(System.currentTimeMillis())
        private fun nextOrderTag(): String = "$TAG_ORDER_PREFIX${orderSequence.incrementAndGet()}"

        // Stable mapping between our Long downloadId (stored in the DB) and the
        // WorkManager unique work name, so getProgress/cancel can find the job.
        private fun downloadIdFor(key: String): Long = key.hashCode().toLong()

        private fun idToWorkName(downloadId: Long): String = "findroid_dl_$downloadId"
    }
}
