package com.nuvio.app.features.downloads

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.nuvio.app.core.ui.*
import com.nuvio.app.features.debrid.DebridStreamResolution
import com.nuvio.app.features.details.MetaVideo
import kotlinx.coroutines.delay
import nuvio.composeapp.generated.resources.*
import org.jetbrains.compose.resources.stringResource
import org.jetbrains.compose.resources.pluralStringResource

@Composable
internal fun SpeedChoice(compact: Boolean = false, narrow: Boolean = false) {
    val limit by DownloadRate.limit.collectAsState()
    val options = listOf(0, 512, 1024, 2048, 5120, 10240, 20480).map {
        NuvioDropdownOption(it.toString(), when (it) {
            0 -> stringResource(Res.string.batch_unlimited)
            512 -> "512 KiB/s"
            else -> "${it / 1024} MiB/s"
        })
    }
    val title = stringResource(Res.string.batch_speed)
    if (compact) {
        val label = options.firstOrNull { it.key == limit.toString() }?.label ?: options.first().label
        NuvioDropdownChip(title, if (narrow) label else "$title · $label", limit.toString(), options,
            onSelected = { DownloadRate.set(it.key.toInt()) }, modifier = Modifier.padding(vertical = 7.dp).widthIn(max = 218.dp))
    } else BatchChoice(title, limit.toString(), options) { DownloadRate.set(it.toInt()) }
}

@Composable
internal fun StorageEstimate(episodes: List<MetaVideo>, resolution: DebridStreamResolution?, preview: BatchSource?) {
    if (episodes.isEmpty()) return
    val free by produceState(DownloadsStorage.freeBytes()) {
        while (true) {
            delay(10_000)
            value = DownloadsStorage.freeBytes()
        }
    }
    val sample = remember(preview) { preview?.stream?.estimatedSize() }
    val height = preview?.resolution?.value?.takeIf { it > 0 } ?: resolution?.value ?: 2160
    val estimate = sample?.let { it.coerceAtMost(Long.MAX_VALUE / episodes.size) * episodes.size }
        ?: episodes.sumOf { approximateBytes(it.runtime, height) }
    BatchNote(stringResource(Res.string.batch_estimate, formatBytes(estimate), formatBytes(free)))
    if (insufficientSpace(free, estimate, 0L)) Text(stringResource(Res.string.batch_space), color = MaterialTheme.colorScheme.error)
}

internal fun approximateBytes(minutes: Int?, height: Int): Long {
    val bitrateMbps = when {
        height >= 2160 -> 16
        height >= 1080 -> 5
        height >= 720 -> 3
        else -> 1
    }
    return (minutes?.takeIf { it in 1..600 } ?: 45) * 60L * bitrateMbps * 125_000L
}

internal data class SelectionGroup(val label: String, val rows: List<Pair<String, String>>)

@Composable
internal fun SelectionRow(label: String, checked: Boolean, group: Boolean, file: DownloadItem? = null, toggle: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().toggleable(checked, role = Role.Checkbox, onValueChange = toggle)
        .padding(start = if (group) 0.dp else 16.dp).heightIn(min = 44.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Checkbox(checked, onCheckedChange = null, colors = CheckboxDefaults.colors(checkedColor = MaterialTheme.nuvio.colors.accent))
        if (file != null) DownloadThumbnail(file.landscapeArtwork(),
            Modifier.padding(start = 12.dp, top = 4.dp, bottom = 4.dp).width(72.dp))
        Text(label, Modifier.weight(1f).padding(horizontal = 12.dp), maxLines = 2, overflow = TextOverflow.Ellipsis,
            color = MaterialTheme.nuvio.colors.textPrimary,
            style = if (group) MaterialTheme.typography.titleSmall else MaterialTheme.typography.bodyMedium)
        if (file != null) BatchNote(formatBytes(file.sizeOnDiskBytes))
    }
}

@Composable
internal fun SelectionDialog(
    title: String, ids: List<String>, initial: Set<String>, groups: List<SelectionGroup>,
    onClose: () -> Unit, apply: (Set<String>) -> Unit,
) {
    var selection by remember { mutableStateOf(initial) }
    val valid = selection.intersect(ids.toSet())
    val all = valid.size == ids.size
    DialogSurface(onDismissRequest = onClose, title = title) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            BatchNote(stringResource(Res.string.batch_selected, valid.size))
            NuvioActionLabel(stringResource(if (all) Res.string.batch_deselect else Res.string.batch_select_all)) {
                selection = if (all) emptySet() else ids.toSet()
            }
        }
        LazyColumn(Modifier.weight(1f, fill = false).heightIn(max = 400.dp)) {
            groups.forEach { group ->
                val keys = group.rows.map { it.first }
                if (keys.size > 1) item {
                    SelectionRow(group.label, valid.containsAll(keys), true) {
                        selection = if (it) valid + keys else valid - keys.toSet()
                    }
                }
                items(group.rows, key = { it.first }) { (id, name) ->
                    SelectionRow(name, id in valid, false) { selection = if (it) valid + id else valid - id }
                }
            }
        }
        DialogButtons {
            DialogButton(stringResource(Res.string.action_cancel), onClose)
            DialogButton(stringResource(Res.string.action_done),
                { apply(valid) }, enabled = valid.isNotEmpty(),
                style = DialogButtonStyle.Primary)
        }
    }
}

@Composable
internal fun OfflineManager(items: List<DownloadItem>, speeds: Map<String, Long> = emptyMap()) {
    val active = items.filter { it.status == DownloadStatus.Downloading }
    val summary: @Composable () -> Unit = {
        if (active.size > 1) TransferOverview(active, speeds)
        else if (items.isNotEmpty()) {
            val titles = items.distinctBy { it.parentMetaId }.size
            val count = if (items.all { it.isEpisode }) {
                pluralStringResource(Res.plurals.downloads_episodes, items.size, items.size)
            } else pluralStringResource(Res.plurals.downloads_titles, titles, titles)
            BatchNote(count + DownloadTextSeparator + formatBytes(items.sumOf { it.sizeOnDiskBytes }))
        }
    }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val narrow = maxWidth < 480.dp
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Box(Modifier.weight(1f)) { summary() }
            SpeedChoice(compact = true, narrow = narrow)
        }
    }
}

internal fun List<DownloadItem>.playbackTarget(status: (DownloadItem) -> DownloadWatchStatus): DownloadItem? {
    val playable = filter { it.isPlayable }
    return playable.firstOrNull { status(it).progress > 0f }
        ?: playable.firstOrNull { !status(it).isWatched }
        ?: playable.firstOrNull()
}

@Composable
internal fun DownloadSeasonBar(
    seasons: List<Int>, selected: Int?, onSelect: (Int?) -> Unit,
    next: DownloadItem?, resume: Boolean, onPlay: (DownloadItem) -> Unit,
) {
    val colors = MaterialTheme.nuvio.colors
    FlowRow(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalArrangement = Arrangement.spacedBy(10.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp), itemVerticalAlignment = Alignment.CenterVertically) {
        if (next != null) {
            Surface(onClick = { onPlay(next) }, shape = CircleShape, color = colors.textPrimary,
                contentColor = colors.background) {
                Row(Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Rounded.PlayArrow, null, Modifier.size(18.dp))
                    Text(stringResource(if (resume) Res.string.batch_resume else Res.string.batch_play) +
                        " " + next.episodeCode().orEmpty(), style = MaterialTheme.typography.labelLarge)
                }
            }
        }
        if (seasons.size > 1) {
            Row(Modifier.weight(1f).widthIn(min = 160.dp).horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                (listOf<Int?>(null) + seasons).forEach { number ->
                    val label = when (number) {
                        null -> stringResource(Res.string.batch_all_seasons)
                        0 -> stringResource(Res.string.episodes_specials)
                        else -> stringResource(Res.string.episodes_season, number)
                    }
                    Surface(onClick = { onSelect(number) }, shape = CircleShape,
                        color = if (selected == number) colors.surfaceCard else androidx.compose.ui.graphics.Color.Transparent) {
                        Text(label, Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                            style = MaterialTheme.typography.labelLarge,
                            color = if (selected == number) colors.textPrimary else colors.textSecondary)
                    }
                }
            }
        }
    }
}

@Composable
internal fun DeleteSelectionHeader(
    ids: Set<String>, selected: Set<String>, change: (Set<String>?) -> Unit, confirm: () -> Unit,
) {
    val all = selected.containsAll(ids)
    FlowRow(Modifier.fillMaxWidth().background(MaterialTheme.nuvio.colors.background).padding(vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp),
        itemVerticalAlignment = Alignment.CenterVertically) {
        NuvioActionLabel(stringResource(Res.string.action_cancel)) { change(null) }
        NuvioActionLabel(stringResource(if (all) Res.string.batch_deselect else Res.string.batch_select_all)) {
            change(if (all) emptySet() else ids)
        }
        BatchNote(stringResource(Res.string.batch_selected, selected.size))
        if (selected.isNotEmpty()) {
            Surface(onClick = confirm, shape = CircleShape, color = MaterialTheme.nuvio.colors.danger.copy(alpha = 0.14f)) {
                Text(stringResource(Res.string.action_delete), Modifier.padding(horizontal = 16.dp, vertical = 9.dp),
                    color = MaterialTheme.nuvio.colors.danger, style = MaterialTheme.typography.labelLarge)
            }
        }
    }
}

@Composable
internal fun ConfirmDelete(items: List<DownloadItem>, close: () -> Unit, delete: () -> Unit) {
    val bytes = items.sumOf { if (it.status == DownloadStatus.Completed) it.sizeOnDiskBytes else it.downloadedBytes }
    DialogSurface(onDismissRequest = close, title = if (items.size == 1) stringResource(Res.string.batch_delete_one)
        else stringResource(Res.string.batch_delete, items.size)) {
        BatchNote(stringResource(Res.string.batch_delete_hint, formatBytes(bytes)))
        DialogButtons {
            DialogButton(stringResource(Res.string.action_cancel), close)
            DialogButton(stringResource(Res.string.action_delete), delete, style = DialogButtonStyle.Destructive)
        }
    }
}
