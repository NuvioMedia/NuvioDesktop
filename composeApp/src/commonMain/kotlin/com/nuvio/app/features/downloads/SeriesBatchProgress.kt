package com.nuvio.app.features.downloads

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.clickable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.List
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.zIndex
import com.nuvio.app.core.network.NetworkCondition
import com.nuvio.app.core.network.NetworkStatusRepository
import com.nuvio.app.features.p2p.P2pSettingsRepository
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nuvio.app.core.ui.*
import com.nuvio.app.features.details.MetaVideo
import nuvio.composeapp.generated.resources.*
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource
import kotlinx.coroutines.launch

private const val QueueMoveMillis = 280

internal fun BatchProgress.fraction(items: List<DownloadItem>): Float {
    if (episodes.isEmpty()) return 0f
    val keys = episodes.mapTo(mutableSetOf()) { it.episodeKey() }
    return items.filter { it.parentMetaId == meta.id && it.episodeKey() in keys }
        .sumOf { if (it.status == DownloadStatus.Completed) 1.0 else it.progressFraction.toDouble() }
        .toFloat().div(episodes.size).coerceIn(0f, 1f)
}

@Composable
internal fun QueueAction(icon: ImageVector, label: String, onClick: () -> Unit) {
    val tokens = MaterialTheme.nuvio
    Surface(
        onClick = onClick,
        shape = tokens.shapes.compactCard,
        color = tokens.colors.textPrimary.copy(alpha = 0.07f),
        contentColor = tokens.colors.textPrimary,
    ) {
        Row(Modifier.heightIn(min = 34.dp).padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
            Icon(icon, null, Modifier.size(17.dp))
            Text(label, style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
internal fun SeriesBatchSummary(
    inShow: Boolean,
    speeds: Map<String, Long>,
    onOpenActions: (DownloadItem) -> Unit,
) {
    val plan by SeriesBatch.progress.collectAsStateWithLifecycle()
    val batch = plan ?: return
    val waiting by SeriesBatch.backlog.collectAsStateWithLifecycle()
    val downloads by DownloadsRepository.uiState.collectAsStateWithLifecycle()
    val items = downloads.items
    val indexed = remember(items, batch.meta.id) {
        items.filter { it.parentMetaId == batch.meta.id }.associateBy { it.episodeKey() }
    }
    val saved = batch.episodes.count { indexed[it.episodeKey()]?.status == DownloadStatus.Completed }
    val standalone = !batch.meta.hasEpisodes
    val current = batch.current
    val active = current?.let { indexed[it.episodeKey()] }
    val progress by animateFloatAsState(batch.fraction(items), label = "seriesDownloadProgress")
    val tokens = MaterialTheme.nuvio
    val network by NetworkStatusRepository.uiState.collectAsStateWithLifecycle()
    val settings by P2pSettingsRepository.uiState.collectAsStateWithLifecycle()
    val queued by DownloadTorrentStatsStore.queued.collectAsStateWithLifecycle()
    val playing by SeriesBatch.playingHash.collectAsStateWithLifecycle()
    var showQueue by remember(batch.meta.id) { mutableStateOf(false) }
    var stop by remember(batch.meta.id) { mutableStateOf(false) }
    var switching by remember { mutableStateOf<String?>(null) }
    val next = batch.episodes.getOrNull(batch.cursor + if (active == null) 0 else 1)
    val remaining = waiting.sumOf { it.episodes.size } + (batch.episodes.size - batch.cursor - 1).coerceAtLeast(0)
    val counts = if (standalone) null else stringResource(Res.string.batch_finished, saved, batch.episodes.size)
    val stale by produceState(false, active?.id, active?.downloadedBytes, active?.status) {
        value = false
        if (active?.status == DownloadStatus.Downloading) {
            kotlinx.coroutines.delay(60_000)
            value = true
        }
    }
    val status = when {
        !batch.running -> if (saved == batch.episodes.size) stringResource(Res.string.batch_saved)
            else stringResource(Res.string.batch_attention, batch.episodes.size - saved)
        active?.status == DownloadStatus.Paused -> stringResource(Res.string.batch_paused)
        network.condition == NetworkCondition.NoInternet -> stringResource(Res.string.batch_offline)
        !settings.p2pEnabled -> stringResource(Res.string.batch_consent)
        active == null -> stringResource(Res.string.batch_search)
        active.status == DownloadStatus.Failed -> stringResource(Res.string.downloads_status_failed)
        active.shouldWait(queued, playing) -> stringResource(Res.string.downloads_torrent_waiting)
        stale -> stringResource(Res.string.batch_stalled)
        else -> active.providerName
    }
    val title = if (inShow) current?.let { it.code() + "  " + it.title } ?: batch.meta.name else batch.meta.name
    val actions: @Composable () -> Unit = {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            QueueAction(Icons.AutoMirrored.Rounded.List, stringResource(Res.string.batch_manage)) { showQueue = true }
            if (active != null && active.status != DownloadStatus.Completed) {
                TransferButton(active, active.progressFraction, active::toggleTransfer)
            }
            IconButton(onClick = { if (batch.running) stop = true else SeriesBatch.clear() }, modifier = Modifier.size(34.dp)) {
                Icon(if (batch.running) Icons.Rounded.StopCircle else Icons.Rounded.Close,
                    stringResource(if (batch.running) Res.string.batch_stop else Res.string.action_close),
                    Modifier.size(21.dp), tint = tokens.colors.textSecondary)
            }
        }
    }
    Surface(shape = tokens.shapes.compactCard, color = tokens.colors.surface) {
        BoxWithConstraints(Modifier.fillMaxWidth().padding(16.dp)) {
            val wide = maxWidth >= 570.dp
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(11.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Box(contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(progress = { progress }, modifier = Modifier.size(42.dp),
                            color = tokens.colors.accent, trackColor = tokens.colors.borderDefault, strokeWidth = 3.dp)
                        Icon(if (saved == batch.episodes.size) Icons.Rounded.Check else Icons.Rounded.Download,
                            null, Modifier.size(20.dp), tint = tokens.colors.textPrimary)
                    }
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Text(title, style = MaterialTheme.typography.titleMedium, maxLines = 1,
                            overflow = TextOverflow.Ellipsis, color = tokens.colors.textPrimary)
                        BatchNote(listOfNotNull(counts,
                            (batch.activeResolution ?: batch.quality)?.label ?: stringResource(Res.string.batch_highest),
                            if (remaining > 0) stringResource(Res.string.batch_queued_count, remaining) else null
                        ).joinToString(DownloadTextSeparator))
                    }
                    if (wide) actions()
                }
                if (current != null) {
                    val transfer = active?.takeIf { it.status != DownloadStatus.Completed }
                    val info = listOfNotNull(if (inShow || standalone) null else current.code(), status,
                        if (batch.matches != null && active?.id == batch.transferId && status == active?.providerName)
                            stringResource(Res.string.batch_matches, batch.matches) else null)
                    Column(Modifier.fillMaxWidth().then(if (transfer == null) Modifier else Modifier.clickable {
                        onOpenActions(transfer)
                    }), verticalArrangement = Arrangement.spacedBy(7.dp)) {
                        val details = transfer?.takeIf { it.status == DownloadStatus.Downloading }?.let {
                            activeStatusText(it, speeds[it.id]?.takeUnless { stale })
                        }
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(info.joinToString(DownloadTextSeparator), Modifier.weight(1f),
                                style = MaterialTheme.typography.bodySmall, color = tokens.colors.textSecondary,
                                maxLines = 1, overflow = TextOverflow.Ellipsis)
                            if (wide && details != null) BatchNote(details)
                        }
                        if (!wide && details != null) BatchNote(details)
                        if (transfer?.errorMessage == InsufficientStorage) {
                            BatchNote(stringResource(Res.string.batch_space_paused))
                        }
                        if (transfer?.hasKnownSize == true) {
                            val fraction by animateFloatAsState(transfer.progressFraction, label = "episodeProgress")
                            LinearProgressIndicator(progress = { fraction }, modifier = Modifier.fillMaxWidth().height(4.dp),
                                color = tokens.colors.accent, trackColor = tokens.colors.borderDefault,
                                gapSize = 0.dp, drawStopIndicator = {})
                        }
                    }
                } else if (saved != batch.episodes.size) BatchNote(status)
                if (!wide) actions()
            }
        }
    }
    if (showQueue) {
        DialogSurface(onDismissRequest = { showQueue = false }, title = stringResource(Res.string.batch_queue)) {
            if (next != null) {
                ProviderChoice(batchProviders(batch.meta.type, next.id), batch.providerId,
                    title = stringResource(if (active == null) Res.string.batch_provider else Res.string.batch_next),
                    select = SeriesBatch::changeProvider)
            }
            if (active != null && canSwitch(active, active.id)) {
                QueueAction(Icons.Rounded.SwapHoriz, stringResource(Res.string.batch_change) + " · " + active.providerName) {
                    showQueue = false
                    switching = active.id
                }
            }
            LazyColumn(Modifier.weight(1f, fill = false).heightIn(max = 400.dp),
                verticalArrangement = Arrangement.spacedBy(3.dp)) {
                itemsIndexed(batch.episodes, key = { _, video -> video.id }) { position, video ->
                    val item = indexed[video.episodeKey()]
                    val label = when {
                        item?.status == DownloadStatus.Completed -> stringResource(Res.string.batch_saved)
                        item?.status == DownloadStatus.Paused -> stringResource(Res.string.batch_paused)
                        item?.status == DownloadStatus.Downloading -> if (item.hasKnownSize) {
                            "${(item.progressFraction * 100).toInt()}%"
                        } else formatBytes(item.downloadedBytes)
                        item?.status == DownloadStatus.Failed || video.id in batch.errors -> stringResource(Res.string.downloads_status_failed)
                        video.id in batch.missing -> stringResource(Res.string.batch_unmatched)
                        position == batch.cursor -> status
                        position < batch.cursor -> stringResource(Res.string.batch_removed)
                        else -> stringResource(Res.string.batch_waiting)
                    }
                    EpisodeQueueRow(video, label, position == batch.cursor, position > batch.cursor && item == null,
                        if (position > batch.cursor + 1 && item == null) Res.string.batch_promote else null,
                        batch, Modifier.animateItem(placementSpec = tween(QueueMoveMillis)))
                }
                waiting.forEach { pending ->
                    item { Text(pending.meta.name, Modifier.padding(top = 10.dp), style = MaterialTheme.typography.titleMedium) }
                    itemsIndexed(pending.episodes, key = { _, video -> "waiting:${pending.meta.id}:${video.id}" }) { position, video ->
                        EpisodeQueueRow(video, stringResource(Res.string.batch_waiting), false, true,
                            if (position > 0) Res.string.batch_move_first else null,
                            pending, Modifier.animateItem(placementSpec = tween(QueueMoveMillis)))
                    }
                }
            }
            DialogButtons {
                DialogButton(stringResource(Res.string.action_close), { showQueue = false })
                val retry = batch.episodes.filter { it.id in batch.missing || it.id in batch.errors }
                    .filter { it.episodeKey() !in indexed }
                if (!batch.running && retry.isNotEmpty()) {
                    DialogButton(stringResource(Res.string.batch_retry), {
                        showQueue = false
                        SeriesBatch.start(BatchProgress(batch.meta, retry, batch.quality, null))
                    }, style = DialogButtonStyle.Primary)
                }
            }
        }
    }
    if (stop && batch.running) {
        var cancelFile by remember(active?.id) { mutableStateOf(false) }
        DialogSurface(onDismissRequest = { stop = false }, message = stringResource(Res.string.batch_stop_hint)) {
            if (active != null && active.status != DownloadStatus.Completed) {
                Row(Modifier.fillMaxWidth().clickable { cancelFile = !cancelFile }, verticalAlignment = Alignment.CenterVertically) {
                    androidx.compose.material3.Checkbox(cancelFile, { cancelFile = it })
                    Text(stringResource(Res.string.batch_stop_all), style = MaterialTheme.typography.bodyMedium)
                }
            }
            DialogButtons {
                DialogButton(stringResource(Res.string.action_cancel), { stop = false })
                DialogButton(stringResource(Res.string.batch_stop), {
                    SeriesBatch.clear()
                    if (cancelFile && active != null) DownloadsRepository.cancelIfIncomplete(active.id)
                }, style = DialogButtonStyle.Destructive)
            }
        }
    }
    if (active != null && switching == active.id && canSwitch(active, active.id)) {
        SwitchTorrentDialog(active) { switching = null }
    }
}

private fun MetaVideo.code() = com.nuvio.app.core.i18n.localizedSeasonEpisodeCode(season, episode).orEmpty()

@Composable
internal fun TransferOverview(active: List<DownloadItem>, speeds: Map<String, Long>) {
    val now by produceState(DownloadsClock.nowEpochMs()) {
        while (true) {
            kotlinx.coroutines.delay(5_000)
            value = DownloadsClock.nowEpochMs()
        }
    }
    val speed = active.filter { now - it.updatedAtEpochMs < 15_000L }.sumOf { speeds[it.id] ?: 0L }
    val received = active.sumOf { it.downloadedBytes }
    val total = active.takeIf { group -> group.all { it.hasKnownSize } }?.sumOf { it.totalBytes ?: 0L }
    val details = listOfNotNull(
        stringResource(Res.string.batch_active, active.size),
        if (total != null) "${formatBytes(received)} / ${formatBytes(total)}" else formatBytes(received),
        stringResource(Res.string.downloads_speed, formatBytes(speed)),
    )
    BatchNote(details.joinToString(DownloadTextSeparator))
}

@Composable
private fun EpisodeQueueRow(
    video: MetaVideo, label: String, current: Boolean, editable: Boolean,
    promoteLabel: StringResource?, batch: BatchProgress,
    modifier: Modifier,
) {
    val tokens = MaterialTheme.nuvio
    // The promoted row crosses its neighbours. Give it an opaque surface above them.
    val lift = remember(video.id) { Animatable(0f) }
    val scope = rememberCoroutineScope()
    val upNext = editable && promoteLabel == null
    val tint = if (current) 0.08f else lift.value
    val color = tokens.colors.textPrimary.copy(alpha = tint).compositeOver(tokens.colors.surfaceDialog)
    Surface(modifier = modifier.zIndex(if (upNext) 1f else 0f), color = color, shape = tokens.shapes.compactCard) {
        Row(Modifier.fillMaxWidth().heightIn(min = 44.dp).padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (video.episode != null) Text(video.code(), style = MaterialTheme.typography.labelMedium, color = tokens.colors.textSecondary)
            Text(video.title, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium,
                color = tokens.colors.textPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (promoteLabel != null) IconButton(onClick = {
                scope.launch {
                    lift.snapTo(0.12f)
                    lift.animateTo(0f, tween(durationMillis = 180, delayMillis = QueueMoveMillis))
                }
                SeriesBatch.edit(batch, video, true)
            }, modifier = Modifier.size(32.dp)) {
                Icon(Icons.Rounded.VerticalAlignTop, stringResource(promoteLabel), Modifier.size(17.dp))
            }
            if (editable) IconButton({ SeriesBatch.edit(batch, video, false) }, Modifier.size(32.dp)) {
                Icon(Icons.Rounded.Close, stringResource(Res.string.batch_remove), Modifier.size(17.dp))
            } else Text(label, Modifier.widthIn(max = 130.dp), style = MaterialTheme.typography.labelMedium,
                color = if (current) tokens.colors.textPrimary else tokens.colors.textSecondary,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}
