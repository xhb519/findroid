package dev.jdtech.jellyfin.utils

import dev.jdtech.jellyfin.models.FindroidItem
import dev.jdtech.jellyfin.models.FindroidSource
import dev.jdtech.jellyfin.models.UiText

interface Downloader {
    suspend fun downloadItem(
        item: FindroidItem,
        sourceId: String,
        storageIndex: Int = 0,
    ): Pair<Long, UiText?>

    suspend fun cancelDownload(item: FindroidItem, downloadId: Long)

    /** Cancel a single in-flight file identified by its WorkManager work id. */
    suspend fun cancelDownloadByWorkId(workId: String)

    /** Cancel every active download (video files and external streams). */
    suspend fun cancelAllDownloads()

    /** Re-enqueue a failed task from its WorkManager work id. */
    suspend fun retryDownloadByWorkId(workId: String): Boolean

    suspend fun deleteItem(item: FindroidItem, source: FindroidSource)

    suspend fun getProgress(downloadId: Long?): Pair<Int, Int>

    suspend fun getDownloadQueue(): List<DownloadTaskInfo>
}
