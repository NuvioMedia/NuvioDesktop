package com.nuvio.app.features.downloads

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nuvio.app.core.ui.*
import com.nuvio.app.features.debrid.DebridStreamResolution
import com.nuvio.app.features.p2p.P2pSettingsRepository
import com.nuvio.app.features.profiles.ProfileRepository
import nuvio.composeapp.generated.resources.*
import org.jetbrains.compose.resources.stringResource

internal fun canSwitch(item: DownloadItem?, expectedId: String): Boolean =
    item != null && item.id == expectedId && item.torrentSource != null && item.status != DownloadStatus.Completed

@Composable
internal fun SwitchTorrentDialog(item: DownloadItem, close: () -> Unit) {
    val profile = remember { ProfileRepository.activeProfileId }
    val plan by SeriesBatch.progress.collectAsStateWithLifecycle()
    val batch = plan?.takeIf { it.owns(item) }
    var resolution by remember(item.id) { mutableStateOf<DebridStreamResolution?>(batch?.quality) }
    var applyToQueue by remember { mutableStateOf(false) }
    var attempt by remember { mutableIntStateOf(0) }
    var results by remember(resolution, attempt) { mutableStateOf<List<ProviderResult>?>(null) }
    var choice by remember(resolution, attempt) { mutableIntStateOf(0) }
    var error by remember(resolution, attempt) { mutableStateOf(false) }
    val settings by remember {
        P2pSettingsRepository.ensureLoaded()
        P2pSettingsRepository.uiState
    }.collectAsStateWithLifecycle()
    LaunchedEffect(item.id, resolution, attempt, settings.p2pEnabled) {
        if (!settings.p2pEnabled) return@LaunchedEffect
        val providers = batchProviders(item.contentType, item.videoId)
        val used = DownloadsRepository.uiState.value.items.usedFiles(item.parentMetaId)
        results = searchProviders(item.contentType, item.videoId, providers, resolution, used, refresh = true)
            .map { provider ->
                if (resolution != null) provider else provider.copy(
                    streams = provider.streams.sortedByDescending { provider.resolutionOf(it).value },
                )
            }
            .sortedWith(compareBy<ProviderResult> { it.id == item.providerAddonId }.thenByDescending { it.streams.size })
    }
    val options = results.orEmpty().filter { it.streams.isNotEmpty() }
    val picked = options.getOrNull(choice)
    DialogSurface(onDismissRequest = close, title = stringResource(Res.string.batch_change)) {
        BatchNote(listOfNotNull(item.episodeLabel() ?: item.title, item.providerName).joinToString(DownloadTextSeparator))
        ResolutionChoice(resolution, if (resolution == null) picked?.streams?.firstOrNull()?.batchResolution() else null) {
            resolution = it
        }
        when {
            !settings.p2pEnabled -> BatchNote(stringResource(Res.string.downloads_enqueue_p2p_disabled))
            results == null -> BatchNote(stringResource(Res.string.batch_search))
            picked == null || error -> {
                val failed = error || results.orEmpty().any { it.failed }
                BatchNote(stringResource(if (failed) Res.string.batch_failed else Res.string.batch_no_matches))
            }
            else -> {
                val choices = options.mapIndexed { index, result ->
                    NuvioDropdownOption(index.toString(), stringResource(Res.string.batch_streams, result.name, result.streams.size))
                }
                BatchChoice(stringResource(Res.string.batch_provider), choice.toString(), choices) { choice = it.toInt() }
                if (batch != null && batch.cursor + 1 < batch.episodes.size && resolution == batch.quality) {
                    Row(Modifier.fillMaxWidth().toggleable(applyToQueue) { applyToQueue = it },
                        verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = applyToQueue, onCheckedChange = null)
                        Text(stringResource(Res.string.batch_pending_hint))
                    }
                }
                BatchNote(stringResource(Res.string.batch_switch_hint))
            }
        }
        DialogButtons {
            DialogButton(stringResource(Res.string.action_cancel), close)
            if (results != null && (picked == null || error)) {
                DialogButton(stringResource(Res.string.action_retry), { attempt++ })
            } else {
                DialogButton(stringResource(Res.string.batch_switch), style = DialogButtonStyle.Primary,
                    enabled = picked != null && settings.p2pEnabled, onClick = {
                        val provider = picked ?: return@DialogButton
                        val current = DownloadsRepository.uiState.value.items.firstOrNull { it.id == item.id }
                        if (!canSwitch(current, item.id) || profile != ProfileRepository.activeProfileId) {
                            close()
                            return@DialogButton
                        }
                        if (batchProviders(item.contentType, item.videoId).none { it.addonId == provider.id }) {
                            error = true
                            return@DialogButton
                        }
                        val used = DownloadsRepository.uiState.value.items.usedFiles(item.parentMetaId)
                        val stream = provider.streams.firstOrNull { candidate ->
                            val file = candidate.torrentFile() ?: return@firstOrNull false
                            used.none(file::conflicts)
                        }
                        if (stream == null) {
                            error = true
                            return@DialogButton
                        }
                        val result = DownloadsRepository.enqueueFromStream(
                            item.contentType, item.videoId, item.parentMetaId, item.parentMetaType,
                            item.title, item.logo, item.poster, item.background, item.seasonNumber,
                            item.episodeNumber, item.episodeTitle, item.episodeThumbnail, stream,
                        )
                        if (result == DownloadEnqueueResult.Replaced) {
                            if (applyToQueue && batch != null && batch.quality == resolution) SeriesBatch.changeProvider(provider.id)
                            close()
                        } else error = true
                    })
            }
        }
    }
}
