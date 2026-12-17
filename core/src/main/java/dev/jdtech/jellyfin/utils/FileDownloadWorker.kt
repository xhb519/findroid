package dev.jdtech.jellyfin.utils

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.net.wifi.WifiManager
import android.os.Build
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.WorkerParameters
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import dev.jdtech.jellyfin.core.R as CoreR
import dev.jdtech.jellyfin.database.ServerDatabaseDao
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import timber.log.Timber

/**
 * Downloads a single file in-app using OkHttp, with HTTP Range resume support.
 *
 * Runs as an expedited foreground worker so it survives the app going to the
 * background: a partial wake lock + Wi-Fi lock keep the device and radio awake,
 * and a persistent notification keeps the worker in the foreground.
 *
 * The file is written to a `.part` temp path; the caller passes the final path.
 * On completion the `.part` file is renamed to the final path. On resume, the
 * size of the `.part` file is used as the Range offset.
 */
@HiltWorker
class FileDownloadWorker
@AssistedInject
constructor(
    @Assisted private val appContext: Context,
    @Assisted params: WorkerParameters,
    private val database: ServerDatabaseDao,
) : CoroutineWorker(appContext, params) {

    private val client = OkHttpClient.Builder().build()

    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val url = inputData.getString(KEY_URL)
        val finalPath = inputData.getString(KEY_FINAL_PATH)
        val title = inputData.getString(KEY_TITLE) ?: "Download"
        val sourceId = inputData.getString(KEY_SOURCE_ID)
        val mediaStreamId = inputData.getString(KEY_MEDIA_STREAM_ID)
        if (url.isNullOrBlank() || finalPath.isNullOrBlank()) {
            Timber.e("FileDownloadWorker missing url/finalPath")
            return@withContext Result.failure()
        }

        // Start the foreground service before waiting on the concurrency gate.
        // A worker can sit in the queue for a long time (e.g. behind several large
        // episodes); running as a foreground service exempts it from WorkManager's
        // 10-minute timeout. Only the wake/Wi-Fi locks are held after acquiring a
        // permit, so queued workers don't keep the device awake while idle.
        createChannel()
        setForeground(createForegroundInfo(title))

        // Concurrency gate: at most MAX_CONCURRENT_DOWNLOADS files are transferred
        // at once. Excess workers suspend here (no thread blocking) and resume as
        // soon as a slot is released by a finished/failed download, forming a queue.
        concurrencyGate.acquire()
        try {
            acquireLocks()

            try {
                // completedPath has the ".download" suffix stripped, so the DB path
                // no longer looks like an in-progress download and isDownloaded()
                // flips to true.
                val completedPath = download(url, finalPath, title)
                if (!mediaStreamId.isNullOrBlank()) {
                    database.setMediaStreamPath(UUID.fromString(mediaStreamId), completedPath)
                } else if (!sourceId.isNullOrBlank()) {
                    database.setSourcePath(sourceId, completedPath)
                }
                Timber.d("Download finished: $completedPath")
                Result.success(Data.Builder().putInt(KEY_PROGRESS, 100).build())
            } catch (e: IOException) {
                failureResult("Download failed: $url", e)
            } catch (e: kotlinx.coroutines.CancellationException) {
                // Worker was cancelled by the user (or the system). Let it
                // propagate so WorkManager marks the work CANCELLED instead of
                // FAILED — a cancelled download must not appear as "failed".
                Timber.d(e, "Download cancelled: $url")
                throw e
            } catch (e: Exception) {
                failureResult("Unexpected download error: $url", e)
            } finally {
                releaseLocks()
            }
        } finally {
            concurrencyGate.release()
        }
    }

    private suspend fun download(url: String, finalPath: String, title: String): String {
        val finalFile = File(finalPath)
        val partFile = File(finalPath + PART_SUFFIX)
        finalFile.parentFile?.mkdirs()

        var offset = if (partFile.exists()) partFile.length() else 0L

        // Probe whether the server supports Range requests.
        var supportsRange = false
        if (offset > 0) {
            try {
                val probe = client.newCall(Request.Builder().head().url(url).build()).execute()
                probe.use { response ->
                    supportsRange =
                        response.header("Accept-Ranges")?.contains("bytes", ignoreCase = true) ==
                        true ||
                        response.header("Content-Range") != null
                }
            } catch (e: Exception) {
                Timber.w(e, "Range probe failed, will restart download")
            }
            if (!supportsRange) {
                offset = 0
                if (partFile.exists()) partFile.delete()
            }
        }

        val requestBuilder = Request.Builder().url(url)
        if (offset > 0) requestBuilder.header("Range", "bytes=$offset-")

        client.newCall(requestBuilder.build()).execute().use { response ->
            if (!response.isSuccessful && response.code != 206) {
                throw IOException("HTTP ${response.code}")
            }
            streamToFile(response, partFile, offset, title)
        }

        // Finalize: remove any stale final file and rename .part into place.
        if (finalFile.exists()) finalFile.delete()
        if (!partFile.renameTo(finalFile)) {
            throw IOException("Failed to rename temp file to $finalPath")
        }

        // Mirror the old DownloadReceiver behaviour: strip the ".download" suffix
        // once the file is complete. isDownloaded()/isDownloading() decide state by
        // this suffix, so leaving it would make a finished item appear as still
        // downloading (and the database path would keep the suffix too).
        val completedPath = finalPath.removeSuffix(DOWNLOAD_SUFFIX)
        val completedFile = File(completedPath)
        if (completedPath != finalPath) {
            if (completedFile.exists()) completedFile.delete()
            if (!finalFile.renameTo(completedFile)) {
                throw IOException("Failed to rename completed file to $completedPath")
            }
        }
        return completedPath
    }

    private suspend fun streamToFile(response: Response, partFile: File, offset: Long, title: String) {
        val body = response.body ?: throw IOException("Empty response body")
        val totalFromHeader =
            if (response.code == 206) {
                // Content-Range: bytes start-end/total
                response
                    .header("Content-Range")
                    ?.substringAfterLast('/')
                    ?.toLongOrNull()
            } else {
                body.contentLength().takeIf { it > 0 }
            }
        val totalBytes =
            if (totalFromHeader != null && totalFromHeader > 0) totalFromHeader
            else offset + body.contentLength()
        val append = offset > 0 && response.code == 206

        RandomAccessFile(partFile, "rw").use { out ->
            if (append) out.seek(offset) else { out.setLength(0); out.seek(0) }
            val buffer = ByteArray(BUFFER_SIZE)
            var downloaded = offset
            var lastUpdate = 0L
            // Speed window: bytes transferred since the last progress report over
            // the elapsed wall-clock time. Resumed bytes (offset) are not counted.
            var lastBytes = offset
            var lastSpeedTime = System.currentTimeMillis()
            val input = body.byteStream()
            while (true) {
                val read = input.read(buffer)
                if (read == -1) break
                out.write(buffer, 0, read)
                downloaded += read
                val now = System.currentTimeMillis()
                if (now - lastUpdate > PROGRESS_INTERVAL_MS || downloaded == totalBytes) {
                    lastUpdate = now
                    val progress =
                        if (totalBytes > 0) ((downloaded * 100) / totalBytes).toInt().coerceIn(0, 100)
                        else 0
                    val elapsed = (now - lastSpeedTime).coerceAtLeast(1)
                    val speedBps = ((downloaded - lastBytes) * 1000L) / elapsed
                    lastBytes = downloaded
                    lastSpeedTime = now
                    setProgressAsync(
                        Data.Builder()
                            .putInt(KEY_PROGRESS, progress)
                            .putLong(KEY_DOWNLOADED, downloaded)
                            .putLong(KEY_TOTAL, totalBytes)
                            .putLong(KEY_SPEED, speedBps)
                            .build(),
                    )
                    setForegroundAsync(createForegroundInfo(title, progress))
                }
            }
        }
    }

    /**
     * Transient network errors get a few automatic retries before the task is
     * finally marked FAILED. The .part file is kept between attempts, so a retry
     * resumes from the previous offset via HTTP Range instead of starting over.
     * Permanently failed tasks are left for the user to retry from the queue UI.
     */
    private fun failureResult(reason: String, e: Exception): Result =
        if (runAttemptCount < MAX_AUTO_RETRIES) {
            Timber.w(e, "$reason; retrying (attempt $runAttemptCount)")
            Result.retry()
        } else {
            Timber.e(e, "$reason; giving up after $runAttemptCount attempts")
            Result.failure()
        }

    private fun acquireLocks() {
        val powerManager = appContext.getSystemService(Context.POWER_SERVICE) as PowerManager
        wakeLock =
            powerManager
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "findroid:file-download")
                .apply { setReferenceCounted(false); acquire() }
        val wifiManager =
            appContext.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
        wifiLock =
            wifiManager
                ?.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "findroid:file-download")
                ?.apply { setReferenceCounted(false); acquire() }
    }

    private fun releaseLocks() {
        wakeLock?.let { if (it.isHeld) it.release() }
        wifiLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
        wifiLock = null
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val manager = appContext.getSystemService(NotificationManager::class.java)
            if (manager.getNotificationChannel(CHANNEL_ID) == null) {
                manager.createNotificationChannel(
                    NotificationChannel(
                        CHANNEL_ID,
                        appContext.getString(CoreR.string.download_channel_name),
                        NotificationManager.IMPORTANCE_LOW,
                    ),
                )
            }
        }
    }

    private fun createForegroundInfo(title: String, progress: Int = 0): androidx.work.ForegroundInfo {
        val launchIntent = appContext.packageManager.getLaunchIntentForPackage(appContext.packageName)
        val pendingIntent =
            launchIntent?.let {
                PendingIntent.getActivity(
                    appContext,
                    0,
                    it,
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
                )
            }
        val notification =
            NotificationCompat.Builder(appContext, CHANNEL_ID)
                .setContentTitle(title)
                .setContentText(
                    appContext.getString(CoreR.string.download_keepalive_text),
                )
                .setSmallIcon(android.R.drawable.stat_sys_download)
                .setOngoing(true)
                .setPriority(NotificationCompat.PRIORITY_LOW)
                .setProgress(100, progress, progress == 0)
                .apply { if (pendingIntent != null) setContentIntent(pendingIntent) }
                .build()
        // Android 14+ requires an explicit foreground service type. WorkManager
        // expedited work is documented as the recommended way to run long-running
        // user-initiated data transfer, and is exempt from the dataSync time quota.
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            androidx.work.ForegroundInfo(
                NOTIFICATION_ID,
                notification,
                android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
            )
        } else {
            androidx.work.ForegroundInfo(NOTIFICATION_ID, notification)
        }
    }

    companion object {
        const val KEY_URL = "KEY_URL"
        const val KEY_FINAL_PATH = "KEY_FINAL_PATH"
        const val KEY_TITLE = "KEY_TITLE"
        const val KEY_SOURCE_ID = "KEY_SOURCE_ID"
        const val KEY_MEDIA_STREAM_ID = "KEY_MEDIA_STREAM_ID"
        const val KEY_PROGRESS = "KEY_PROGRESS"
        const val KEY_DOWNLOADED = "KEY_DOWNLOADED"
        const val KEY_TOTAL = "KEY_TOTAL"
        const val KEY_SPEED = "KEY_SPEED"
        const val PART_SUFFIX = ".part"
        private const val DOWNLOAD_SUFFIX = ".download"

        private const val NOTIFICATION_ID = 2002
        private const val CHANNEL_ID = "findroid_file_download"
        private const val BUFFER_SIZE = 64 * 1024
        private const val PROGRESS_INTERVAL_MS = 500L
        private const val MAX_AUTO_RETRIES = 2

        // Process-wide cap on simultaneous file transfers (including external
        // media streams). Workers beyond this limit wait on this gate.
        private const val MAX_CONCURRENT_DOWNLOADS = 5
        private val concurrencyGate = Semaphore(MAX_CONCURRENT_DOWNLOADS)
    }
}
