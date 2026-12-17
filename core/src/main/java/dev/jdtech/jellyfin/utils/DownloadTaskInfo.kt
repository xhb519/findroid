package dev.jdtech.jellyfin.utils

import android.app.DownloadManager

/**
 * Snapshot of one file in the download queue, used by the queue screen.
 *
 * status uses the DownloadManager status constants the rest of the app already
 * relies on, so the existing status colouring/logic can be reused.
 */
data class DownloadTaskInfo(
    val workId: String,
    val title: String,
    val status: Int,
    val progress: Int,
    val downloadedBytes: Long,
    val totalBytes: Long,
    val speedBytesPerSec: Long,
    // Monotonic sequence assigned at enqueue time; lower = added earlier.
    val order: Long = Long.MAX_VALUE,
) {
    val isRunning: Boolean get() = status == DownloadManager.STATUS_RUNNING
}
