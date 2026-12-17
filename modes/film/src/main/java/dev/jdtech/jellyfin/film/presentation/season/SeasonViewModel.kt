package dev.jdtech.jellyfin.film.presentation.season

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.jdtech.jellyfin.core.R as CoreR
import dev.jdtech.jellyfin.models.FindroidSourceType
import dev.jdtech.jellyfin.models.UiText
import dev.jdtech.jellyfin.models.isDownloaded
import dev.jdtech.jellyfin.models.isDownloading
import dev.jdtech.jellyfin.repository.JellyfinRepository
import dev.jdtech.jellyfin.utils.Downloader
import java.util.UUID
import javax.inject.Inject
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import org.jellyfin.sdk.model.api.ItemFields
import timber.log.Timber

@HiltViewModel
class SeasonViewModel
    @Inject
    constructor(
        private val repository: JellyfinRepository,
        private val downloader: Downloader,
    ) : ViewModel() {
        private val _state = MutableStateFlow(SeasonState())
        val state = _state.asStateFlow()

        private val eventsChannel = Channel<UiText>(Channel.BUFFERED)
        val events = eventsChannel.receiveAsFlow()

        lateinit var seasonId: UUID

        fun loadSeason(seasonId: UUID) {
            this.seasonId = seasonId
            viewModelScope.launch {
                try {
                    val season = repository.getSeason(seasonId)
                    val episodes =
                        repository.getEpisodes(
                            seriesId = season.seriesId,
                            seasonId = seasonId,
                            fields = listOf(ItemFields.OVERVIEW),
                        )
                    _state.emit(_state.value.copy(season = season, episodes = episodes))
                } catch (e: Exception) {
                    _state.emit(_state.value.copy(error = e))
                }
            }
        }

        /**
         * Enqueue a download for every episode that is downloadable and not already
         * downloaded / downloading. Each item is isolated so one failure does not
         * abort the whole season, and progress is reported back to the UI.
         */
        private suspend fun downloadAll(storageIndex: Int) {
            // Jellyfin's batch /Shows/{id}/Episodes endpoint does not populate
            // `canDownload`, so it is always false here. Rely on download state
            // instead: anything not downloaded / downloading is a candidate.
            val candidates =
                _state.value.episodes.filter { !it.isDownloaded() && !it.isDownloading() }
            if (candidates.isEmpty()) {
                eventsChannel.send(UiText.StringResource(CoreR.string.batch_download_nothing))
                return
            }

            _state.emit(
                _state.value.copy(
                    isBatchDownloading = true,
                    batchDownloadProgress = 0,
                    batchDownloadTotal = candidates.size,
                ),
            )

            var succeeded = 0
            var failed = 0
            candidates.forEachIndexed { index, episode ->
                try {
                    // The batch endpoint may omit media sources too, so fall back to
                    // fetching them from the item-specific endpoint when needed.
                    val source =
                        episode.sources.firstOrNull { it.type != FindroidSourceType.LOCAL }
                            ?: repository.getMediaSources(episode.id, true)
                                .firstOrNull { it.type != FindroidSourceType.LOCAL }
                    if (source == null) {
                        Timber.e("No remote source found for episode ${episode.id}")
                        failed++
                    } else {
                        val (downloadId, _) =
                            downloader.downloadItem(
                                item = episode,
                                sourceId = source.id,
                                storageIndex = storageIndex,
                            )
                        if (downloadId != -1L) succeeded++ else failed++
                    }
                } catch (e: Exception) {
                    Timber.e(e, "Failed to batch download episode ${episode.id}")
                    failed++
                }
                _state.emit(
                    _state.value.copy(batchDownloadProgress = index + 1),
                )
            }

            _state.emit(_state.value.copy(isBatchDownloading = false))
            eventsChannel.send(
                UiText.StringResource(
                    CoreR.string.batch_download_result,
                    succeeded,
                    failed,
                ),
            )
            loadSeason(seasonId)
        }

        /** Delete the local download of every fully downloaded episode in the season. */
        private suspend fun deleteAllDownloads() {
            val candidates = _state.value.episodes.filter { it.isDownloaded() }
            if (candidates.isEmpty()) {
                eventsChannel.send(UiText.StringResource(CoreR.string.batch_delete_nothing))
                return
            }

            var succeeded = 0
            var failed = 0
            candidates.forEach { episode ->
                try {
                    val source =
                        episode.sources.first { it.type == FindroidSourceType.LOCAL }
                    downloader.deleteItem(item = episode, source = source)
                    succeeded++
                } catch (e: Exception) {
                    Timber.e(e, "Failed to batch delete episode ${episode.id}")
                    failed++
                }
            }

            eventsChannel.send(
                UiText.StringResource(
                    CoreR.string.batch_delete_result,
                    succeeded,
                    failed,
                ),
            )
            loadSeason(seasonId)
        }

        fun onAction(action: SeasonAction) {
            when (action) {
                is SeasonAction.MarkAsPlayed -> {
                    viewModelScope.launch {
                        repository.markAsPlayed(seasonId)
                        loadSeason(seasonId)
                    }
                }
                is SeasonAction.UnmarkAsPlayed -> {
                    viewModelScope.launch {
                        repository.markAsUnplayed(seasonId)
                        loadSeason(seasonId)
                    }
                }
                is SeasonAction.MarkAsFavorite -> {
                    viewModelScope.launch {
                        repository.markAsFavorite(seasonId)
                        loadSeason(seasonId)
                    }
                }
                is SeasonAction.UnmarkAsFavorite -> {
                    viewModelScope.launch {
                        repository.unmarkAsFavorite(seasonId)
                        loadSeason(seasonId)
                    }
                }
                is SeasonAction.DownloadAll -> {
                    viewModelScope.launch { downloadAll(action.storageIndex) }
                }
                is SeasonAction.DeleteAllDownloads -> {
                    viewModelScope.launch { deleteAllDownloads() }
                }
                else -> Unit
            }
        }
    }
