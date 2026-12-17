package dev.jdtech.jellyfin.core.presentation.downloader

import android.os.Handler
import android.os.Looper
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.jdtech.jellyfin.utils.DownloadTaskInfo
import dev.jdtech.jellyfin.utils.Downloader
import javax.inject.Inject
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

@HiltViewModel
class DownloadQueueViewModel @Inject constructor(private val downloader: Downloader) : ViewModel() {
    private val _tasks = MutableStateFlow<List<DownloadTaskInfo>>(emptyList())
    val tasks = _tasks.asStateFlow()

    private val handler = Handler(Looper.getMainLooper())
    private val pollRunnable =
        object : Runnable {
            override fun run() {
                refresh()
                handler.postDelayed(this, POLL_INTERVAL_MS)
            }
        }

    init {
        handler.post(pollRunnable)
    }

    fun refresh() {
        viewModelScope.launch {
            _tasks.emit(downloader.getDownloadQueue())
        }
    }

    fun cancel(workId: String) {
        viewModelScope.launch {
            downloader.cancelDownloadByWorkId(workId)
            refresh()
        }
    }

    fun retry(workId: String) {
        viewModelScope.launch {
            downloader.retryDownloadByWorkId(workId)
            refresh()
        }
    }

    fun cancelAll() {
        viewModelScope.launch {
            downloader.cancelAllDownloads()
            refresh()
        }
    }

    override fun onCleared() {
        super.onCleared()
        handler.removeCallbacksAndMessages(null)
    }

    companion object {
        private const val POLL_INTERVAL_MS = 1000L
    }
}
