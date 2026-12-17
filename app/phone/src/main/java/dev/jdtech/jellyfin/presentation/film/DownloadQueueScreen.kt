package dev.jdtech.jellyfin.presentation.film

import android.app.DownloadManager
import android.text.format.Formatter
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.recalculateWindowInsets
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.ProgressIndicatorDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.jdtech.jellyfin.core.R as CoreR
import dev.jdtech.jellyfin.core.presentation.downloader.DownloadQueueViewModel
import dev.jdtech.jellyfin.presentation.theme.FindroidTheme
import dev.jdtech.jellyfin.presentation.theme.spacings
import dev.jdtech.jellyfin.utils.DownloadTaskInfo
import kotlin.math.roundToInt

private sealed interface CancelTarget {
    data object All : CancelTarget
    data class One(val workId: String) : CancelTarget
}

@Composable
fun DownloadQueueScreen(
    navigateBack: () -> Unit,
    viewModel: DownloadQueueViewModel = hiltViewModel(),
) {
    val tasks by viewModel.tasks.collectAsStateWithLifecycle()

    DownloadQueueScreenLayout(
        tasks = tasks,
        navigateBack = navigateBack,
        onCancel = { viewModel.cancel(it) },
        onRetry = { viewModel.retry(it) },
        onCancelAll = { viewModel.cancelAll() },
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DownloadQueueScreenLayout(
    tasks: List<DownloadTaskInfo>,
    navigateBack: () -> Unit,
    onCancel: (workId: String) -> Unit,
    onRetry: (workId: String) -> Unit,
    onCancelAll: () -> Unit,
) {
    val scrollBehavior = TopAppBarDefaults.pinnedScrollBehavior()
    var pendingCancel by remember { mutableStateOf<CancelTarget?>(null) }

    pendingCancel?.let { target ->
        AlertDialog(
            onDismissRequest = { pendingCancel = null },
            title = {
                Text(
                    text =
                        stringResource(
                            if (target is CancelTarget.All) CoreR.string.cancel_all_downloads
                            else CoreR.string.cancel_download,
                        ),
                )
            },
            text = {
                Text(
                    text =
                        stringResource(
                            if (target is CancelTarget.All) CoreR.string.cancel_all_downloads_message
                            else CoreR.string.cancel_download_message,
                        ),
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        when (target) {
                            is CancelTarget.All -> onCancelAll()
                            is CancelTarget.One -> onCancel(target.workId)
                        }
                        pendingCancel = null
                    },
                ) {
                    Text(text = stringResource(CoreR.string.stop_download))
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingCancel = null }) {
                    Text(text = stringResource(CoreR.string.cancel))
                }
            },
        )
    }

    Scaffold(
        modifier =
            Modifier.fillMaxSize()
                .recalculateWindowInsets()
                .nestedScroll(scrollBehavior.nestedScrollConnection),
        topBar = {
            TopAppBar(
                title = { Text(text = stringResource(CoreR.string.title_download_queue)) },
                navigationIcon = {
                    IconButton(onClick = navigateBack) {
                        Icon(
                            painter = painterResource(CoreR.drawable.ic_arrow_left),
                            contentDescription = null,
                        )
                    }
                },
                actions = {
                    if (tasks.isNotEmpty()) {
                        IconButton(onClick = { pendingCancel = CancelTarget.All }) {
                            Icon(
                                painter = painterResource(CoreR.drawable.ic_trash),
                                contentDescription = stringResource(CoreR.string.cancel_all_downloads),
                            )
                        }
                    }
                },
                windowInsets = WindowInsets.statusBars.union(WindowInsets.displayCutout),
                scrollBehavior = scrollBehavior,
            )
        },
        contentWindowInsets = WindowInsets.statusBars.union(WindowInsets.displayCutout),
    ) { innerPadding ->
        if (tasks.isEmpty()) {
            Text(
                text = stringResource(CoreR.string.no_download_tasks),
                modifier =
                    Modifier.fillMaxSize()
                        .padding(innerPadding)
                        .padding(MaterialTheme.spacings.medium)
                        .padding(top = MaterialTheme.spacings.large),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize().padding(innerPadding),
                contentPadding = androidx.compose.foundation.layout.PaddingValues(MaterialTheme.spacings.medium),
                verticalArrangement = Arrangement.spacedBy(MaterialTheme.spacings.medium),
            ) {
                items(items = tasks, key = { it.workId }) { task ->
                    DownloadTaskCard(
                        task = task,
                        onCancel = { pendingCancel = CancelTarget.One(task.workId) },
                        onRetry = { onRetry(task.workId) },
                    )
                }
            }
        }
    }
}

@Composable
private fun DownloadTaskCard(
    task: DownloadTaskInfo,
    onCancel: () -> Unit,
    onRetry: () -> Unit,
) {
    val context = LocalContext.current
    val animatedProgress by
        animateFloatAsState(
            targetValue = task.progress / 100f,
            animationSpec = ProgressIndicatorDefaults.ProgressAnimationSpec,
        )

    val statusText =
        when (task.status) {
            DownloadManager.STATUS_PENDING -> stringResource(CoreR.string.download_pending)
            DownloadManager.STATUS_FAILED -> stringResource(CoreR.string.download_failed)
            else -> stringResource(CoreR.string.download_downloading)
        }
    val textColor =
        if (task.status == DownloadManager.STATUS_FAILED) MaterialTheme.colorScheme.error
        else MaterialTheme.colorScheme.onSurface
    val progressColor =
        if (task.status == DownloadManager.STATUS_FAILED) MaterialTheme.colorScheme.error
        else ProgressIndicatorDefaults.linearColor

    OutlinedCard(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.fillMaxWidth().padding(MaterialTheme.spacings.medium)) {
            Text(
                text = task.title,
                style = MaterialTheme.typography.bodyLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(MaterialTheme.spacings.small))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(text = statusText, color = textColor, style = MaterialTheme.typography.bodyMedium)
                Text(
                    text = "${task.progress}%",
                    color = textColor,
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
            Spacer(Modifier.height(MaterialTheme.spacings.small))
            if (task.status == DownloadManager.STATUS_PENDING) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            } else {
                LinearProgressIndicator(
                    progress = { animatedProgress },
                    modifier = Modifier.fillMaxWidth(),
                    color = progressColor,
                )
            }
            Spacer(Modifier.height(MaterialTheme.spacings.small))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(MaterialTheme.spacings.small),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    val sizeText =
                        if (task.totalBytes > 0) {
                            "${Formatter.formatFileSize(context, task.downloadedBytes)} / " +
                                Formatter.formatFileSize(context, task.totalBytes)
                        } else {
                            Formatter.formatFileSize(context, task.downloadedBytes)
                        }
                    Text(
                        text = sizeText,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (task.isRunning && task.speedBytesPerSec > 0) {
                        Text(
                            text =
                                stringResource(
                                    CoreR.string.download_speed,
                                    Formatter.formatFileSize(context, task.speedBytesPerSec),
                                ),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                if (task.status == DownloadManager.STATUS_FAILED) {
                    FilledTonalIconButton(onClick = onRetry) {
                        Icon(
                            painter = painterResource(CoreR.drawable.ic_rotate_ccw),
                            contentDescription = stringResource(CoreR.string.retry_download),
                        )
                    }
                }
                FilledTonalIconButton(onClick = onCancel) {
                    Icon(
                        painter = painterResource(CoreR.drawable.ic_trash),
                        contentDescription = stringResource(CoreR.string.cancel_this_download),
                    )
                }
            }
        }
    }
}

@Composable
@Preview
private fun DownloadQueueScreenPreview() {
    FindroidTheme {
        DownloadQueueScreenLayout(
            tasks = emptyList(),
            navigateBack = {},
            onCancel = {},
            onRetry = {},
            onCancelAll = {},
        )
    }
}
