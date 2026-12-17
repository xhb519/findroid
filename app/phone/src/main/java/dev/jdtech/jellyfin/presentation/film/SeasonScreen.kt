package dev.jdtech.jellyfin.presentation.film

import android.content.Intent
import android.os.Environment
import android.os.StatFs
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.PreviewScreenSizes
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.jdtech.jellyfin.PlayerActivity
import dev.jdtech.jellyfin.core.R as CoreR
import dev.jdtech.jellyfin.core.presentation.dummy.dummySeason
import dev.jdtech.jellyfin.film.presentation.season.SeasonAction
import dev.jdtech.jellyfin.film.presentation.season.SeasonState
import dev.jdtech.jellyfin.film.presentation.season.SeasonViewModel
import dev.jdtech.jellyfin.models.FindroidItem
import dev.jdtech.jellyfin.models.isDownloaded
import dev.jdtech.jellyfin.models.isDownloading
import dev.jdtech.jellyfin.presentation.film.components.Direction
import dev.jdtech.jellyfin.presentation.film.components.EpisodeCard
import dev.jdtech.jellyfin.presentation.film.components.ItemButtonsBar
import dev.jdtech.jellyfin.presentation.film.components.ItemHeader
import dev.jdtech.jellyfin.presentation.film.components.ItemPoster
import dev.jdtech.jellyfin.presentation.film.components.ItemTopBar
import dev.jdtech.jellyfin.presentation.film.components.StorageSelectionDialog
import dev.jdtech.jellyfin.presentation.theme.FindroidTheme
import dev.jdtech.jellyfin.presentation.theme.spacings
import dev.jdtech.jellyfin.presentation.utils.rememberSafePadding
import dev.jdtech.jellyfin.utils.ObserveAsEvents
import java.util.UUID
import org.jellyfin.sdk.model.api.BaseItemKind

@Composable
fun SeasonScreen(
    seasonId: UUID,
    navigateBack: () -> Unit,
    navigateHome: () -> Unit,
    navigateToItem: (item: FindroidItem) -> Unit,
    navigateToSeries: (seriesId: UUID) -> Unit,
    viewModel: SeasonViewModel = hiltViewModel(),
) {
    val context = LocalContext.current
    val state by viewModel.state.collectAsStateWithLifecycle()

    LaunchedEffect(true) { viewModel.loadSeason(seasonId = seasonId) }

    ObserveAsEvents(viewModel.events) { message ->
        Toast.makeText(context, message.asString(context.resources), Toast.LENGTH_SHORT).show()
    }

    SeasonScreenLayout(
        state = state,
        onAction = { action ->
            when (action) {
                is SeasonAction.Play -> {
                    val intent = Intent(context, PlayerActivity::class.java)
                    intent.putExtra("itemId", seasonId.toString())
                    intent.putExtra("itemKind", BaseItemKind.SEASON.serialName)
                    context.startActivity(intent)
                }
                is SeasonAction.OnBackClick -> navigateBack()
                is SeasonAction.OnHomeClick -> navigateHome()
                is SeasonAction.NavigateToItem -> navigateToItem(action.item)
                is SeasonAction.NavigateToSeries -> navigateToSeries(action.seriesId)
                else -> Unit
            }
            viewModel.onAction(action)
        },
    )
}

@Composable
private fun SeasonScreenLayout(state: SeasonState, onAction: (SeasonAction) -> Unit) {
    val context = LocalContext.current
    val safePadding = rememberSafePadding()

    val paddingStart = safePadding.start + MaterialTheme.spacings.default
    val paddingEnd = safePadding.end + MaterialTheme.spacings.default
    val paddingBottom = safePadding.bottom + MaterialTheme.spacings.default

    val lazyListState = rememberLazyListState()

    var batchStorageDialogOpen by remember { mutableStateOf(false) }
    var batchDeleteDialogOpen by remember { mutableStateOf(false) }
    var selectedStorageIndex by remember { mutableIntStateOf(0) }

    // The Jellyfin batch episodes endpoint does not populate `canDownload`, so
    // don't gate the batch button on it (the per-episode page uses getItem, which does).
    val downloadableCount =
        state.episodes.count { !it.isDownloaded() && !it.isDownloading() }
    val downloadedCount = state.episodes.count { it.isDownloaded() }

    Box(modifier = Modifier.fillMaxSize()) {
        state.season?.let { season ->
            LazyColumn(
                modifier = Modifier.fillMaxWidth(),
                state = lazyListState,
                contentPadding = PaddingValues(bottom = paddingBottom),
                verticalArrangement = Arrangement.spacedBy(MaterialTheme.spacings.default),
            ) {
                item {
                    ItemHeader(
                        item = season,
                        lazyListState = lazyListState,
                        content = {
                            Row(
                                modifier =
                                    Modifier.align(Alignment.BottomStart)
                                        .padding(start = paddingStart, end = paddingEnd),
                                verticalAlignment = Alignment.Bottom,
                            ) {
                                ItemPoster(
                                    item = season,
                                    direction = Direction.VERTICAL,
                                    modifier =
                                        Modifier.width(120.dp).clip(MaterialTheme.shapes.small),
                                )
                                Spacer(Modifier.width(MaterialTheme.spacings.medium))
                                Column(modifier = Modifier) {
                                    Text(
                                        text = season.seriesName,
                                        overflow = TextOverflow.Ellipsis,
                                        maxLines = 1,
                                        style = MaterialTheme.typography.bodyLarge,
                                    )
                                    Text(
                                        text = season.name,
                                        overflow = TextOverflow.Ellipsis,
                                        maxLines = 3,
                                        style = MaterialTheme.typography.headlineMedium,
                                    )
                                }
                            }
                        },
                    )
                    Spacer(Modifier.height(MaterialTheme.spacings.default.div(2)))
                    ItemButtonsBar(
                        item = season,
                        onPlayClick = { startFromBeginning ->
                            onAction(SeasonAction.Play(startFromBeginning = startFromBeginning))
                        },
                        onMarkAsPlayedClick = {
                            when (season.played) {
                                true -> onAction(SeasonAction.UnmarkAsPlayed)
                                false -> onAction(SeasonAction.MarkAsPlayed)
                            }
                        },
                        onMarkAsFavoriteClick = {
                            when (season.favorite) {
                                true -> onAction(SeasonAction.UnmarkAsFavorite)
                                false -> onAction(SeasonAction.MarkAsFavorite)
                            }
                        },
                        onTrailerClick = {},
                        onDownloadClick = {},
                        onDownloadCancelClick = {},
                        onDownloadDeleteClick = {},
                        modifier =
                            Modifier.padding(start = paddingStart, end = paddingEnd).fillMaxWidth(),
                        canPlay = state.episodes.isNotEmpty(),
                    )
                    Spacer(Modifier.height(MaterialTheme.spacings.small))
                    BatchActionsRow(
                        downloadableCount = downloadableCount,
                        downloadedCount = downloadedCount,
                        isBatchDownloading = state.isBatchDownloading,
                        batchDownloadProgress = state.batchDownloadProgress,
                        batchDownloadTotal = state.batchDownloadTotal,
                        onDownloadClick = {
                            val storageLocations = context.getExternalFilesDirs(null)
                            if (storageLocations.size > 1) {
                                batchStorageDialogOpen = true
                            } else {
                                selectedStorageIndex = 0
                                onAction(SeasonAction.DownloadAll(storageIndex = 0))
                            }
                        },
                        onDeleteClick = { batchDeleteDialogOpen = true },
                        modifier = Modifier.padding(start = paddingStart, end = paddingEnd).fillMaxWidth(),
                    )
                }
                items(items = state.episodes, key = { episode -> episode.id }) { episode ->
                    EpisodeCard(
                        episode = episode,
                        onClick = { onAction(SeasonAction.NavigateToItem(episode)) },
                        modifier = Modifier.padding(start = paddingStart, end = paddingEnd),
                    )
                }
            }
        } ?: run { CircularProgressIndicator(modifier = Modifier.align(Alignment.Center)) }

        ItemTopBar(
            hasBackButton = true,
            hasHomeButton = true,
            onBackClick = { onAction(SeasonAction.OnBackClick) },
            onHomeClick = { onAction(SeasonAction.OnHomeClick) },
        ) {
            Spacer(modifier = Modifier.width(4.dp))
            state.season?.let { season ->
                Button(
                    onClick = { onAction(SeasonAction.NavigateToSeries(season.seriesId)) },
                    modifier = Modifier.alpha(0.7f),
                    colors =
                        ButtonDefaults.buttonColors(
                            containerColor = Color.Black,
                            contentColor = Color.White,
                        ),
                ) {
                    Text(text = season.seriesName, overflow = TextOverflow.Ellipsis, maxLines = 1)
                }
            }
        }
    }

    if (batchStorageDialogOpen) {
        val storageLocations = context.getExternalFilesDirs(null)
        val labels =
            storageLocations.map { dir ->
                val locationStringRes =
                    if (Environment.isExternalStorageRemovable(dir)) CoreR.string.external
                    else CoreR.string.internal
                val locationString = context.getString(locationStringRes)
                val availableMegaBytes = StatFs(dir.path).availableBytes.div(1000000)
                context.getString(CoreR.string.storage_name, locationString, availableMegaBytes)
            }
        StorageSelectionDialog(
            storageLocations = labels,
            onSelect = { index ->
                selectedStorageIndex = index
                onAction(SeasonAction.DownloadAll(storageIndex = index))
                batchStorageDialogOpen = false
            },
            onDismiss = { batchStorageDialogOpen = false },
        )
    }

    if (batchDeleteDialogOpen) {
        AlertDialog(
            title = { Text(text = stringResource(CoreR.string.batch_delete)) },
            text = { Text(text = stringResource(CoreR.string.batch_delete_message)) },
            onDismissRequest = { batchDeleteDialogOpen = false },
            confirmButton = {
                TextButton(
                    onClick = {
                        onAction(SeasonAction.DeleteAllDownloads)
                        batchDeleteDialogOpen = false
                    },
                ) {
                    Text(text = stringResource(CoreR.string.batch_delete))
                }
            },
            dismissButton = {
                TextButton(onClick = { batchDeleteDialogOpen = false }) {
                    Text(text = stringResource(CoreR.string.cancel))
                }
            },
        )
    }
}

@Composable
private fun BatchActionsRow(
    downloadableCount: Int,
    downloadedCount: Int,
    isBatchDownloading: Boolean,
    batchDownloadProgress: Int,
    batchDownloadTotal: Int,
    onDownloadClick: () -> Unit,
    onDeleteClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(MaterialTheme.spacings.small)) {
        // On narrow (portrait) screens the two buttons side by side are too tight
        // for the label + count, so the count gets clipped. Stack them vertically.
        BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
            val downloadButton: @Composable (Modifier) -> Unit = { buttonModifier ->
                Button(
                    onClick = onDownloadClick,
                    enabled = downloadableCount > 0 && !isBatchDownloading,
                    modifier = buttonModifier,
                ) {
                    Icon(
                        painter = painterResource(CoreR.drawable.ic_download),
                        contentDescription = null,
                    )
                    Spacer(Modifier.width(MaterialTheme.spacings.extraSmall))
                    Text(
                        text =
                            stringResource(CoreR.string.batch_download) +
                                if (downloadableCount > 0) " ($downloadableCount)" else "",
                        maxLines = 1,
                    )
                }
            }
            val deleteButton: @Composable (Modifier) -> Unit = { buttonModifier ->
                Button(
                    onClick = onDeleteClick,
                    enabled = downloadedCount > 0 && !isBatchDownloading,
                    modifier = buttonModifier,
                    colors =
                        ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.error,
                            contentColor = MaterialTheme.colorScheme.onError,
                        ),
                ) {
                    Icon(
                        painter = painterResource(CoreR.drawable.ic_trash),
                        contentDescription = null,
                    )
                    Spacer(Modifier.width(MaterialTheme.spacings.extraSmall))
                    Text(
                        text =
                            stringResource(CoreR.string.batch_delete) +
                                if (downloadedCount > 0) " ($downloadedCount)" else "",
                        maxLines = 1,
                    )
                }
            }
            if (maxWidth < 480.dp) {
                Column(verticalArrangement = Arrangement.spacedBy(MaterialTheme.spacings.small)) {
                    downloadButton(Modifier.fillMaxWidth())
                    deleteButton(Modifier.fillMaxWidth())
                }
            } else {
                Row(horizontalArrangement = Arrangement.spacedBy(MaterialTheme.spacings.small)) {
                    downloadButton(Modifier.weight(1f))
                    deleteButton(Modifier.weight(1f))
                }
            }
        }
        if (isBatchDownloading) {
            Column(verticalArrangement = Arrangement.spacedBy(MaterialTheme.spacings.extraSmall)) {
                Text(
                    text =
                        stringResource(
                            CoreR.string.batch_download_progress,
                            batchDownloadProgress,
                            batchDownloadTotal,
                        ),
                    style = MaterialTheme.typography.bodyMedium,
                )
                LinearProgressIndicator(
                    progress = {
                        if (batchDownloadTotal > 0) batchDownloadProgress.toFloat() / batchDownloadTotal else 0f
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
}

@PreviewScreenSizes
@Composable
private fun SeasonScreenLayoutPreview() {
    FindroidTheme { SeasonScreenLayout(state = SeasonState(season = dummySeason), onAction = {}) }
}
