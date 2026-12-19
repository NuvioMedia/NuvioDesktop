package com.nuvio.app.features.downloads

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Checklist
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
import com.nuvio.app.features.streams.InstalledStreamAddonTarget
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
internal fun StorageEstimate(
    type: String, episodes: List<MetaVideo>, quality: DebridStreamResolution,
    providers: List<InstalledStreamAddonTarget>, enabled: Boolean,
) {
    val first = episodes.firstOrNull() ?: return
    val free by produceState(DownloadsStorage.freeBytes()) {
        while (true) {
            delay(10_000)
            value = DownloadsStorage.freeBytes()
        }
    }
    var sample by remember(first.id, providers, quality, enabled) { mutableStateOf<Long?>(null) }
    LaunchedEffect(first.id, providers, quality, enabled) {
        if (!enabled) return@LaunchedEffect
        delay(450)
        sample = searchProviders(type, first.id, providers, quality, emptySet())
            .bestMatch()?.streams?.firstOrNull()?.estimatedSize()
    }
    val estimate = sample?.let { it.coerceAtMost(Long.MAX_VALUE / episodes.size) * episodes.size }
        ?: episodes.sumOf { approximateBytes(it.runtime, quality.value) }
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
private fun SelectionRow(label: String, checked: Boolean, group: Boolean, toggle: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().toggleable(checked, role = Role.Checkbox, onValueChange = toggle)
        .padding(start = if (group) 0.dp else 16.dp).heightIn(min = 44.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Checkbox(checked, onCheckedChange = null, colors = CheckboxDefaults.colors(checkedColor = MaterialTheme.nuvio.colors.accent))
        Text(label, Modifier.padding(start = 12.dp), maxLines = 2, overflow = TextOverflow.Ellipsis,
            style = if (group) MaterialTheme.typography.titleSmall else MaterialTheme.typography.bodyMedium)
    }
}

@Composable
internal fun SelectionDialog(
    title: String, ids: List<String>, initial: Set<String>, groups: List<SelectionGroup>,
    destructive: Boolean = false, onClose: () -> Unit, apply: (Set<String>) -> Unit,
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
            DialogButton(stringResource(if (destructive) Res.string.action_delete else Res.string.action_done),
                { apply(valid) }, enabled = valid.isNotEmpty(),
                style = if (destructive) DialogButtonStyle.Destructive else DialogButtonStyle.Primary)
        }
    }
}

@Composable
internal fun OfflineManager(items: List<DownloadItem>, speeds: Map<String, Long> = emptyMap()) {
    var failures by remember { mutableIntStateOf(0) }
    var selecting by remember { mutableStateOf(false) }
    var confirm by remember { mutableStateOf(emptySet<String>()) }
    var previous by remember { mutableStateOf(emptySet<String>()) }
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
    val actions: @Composable (Boolean) -> Unit = { narrow ->
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            SpeedChoice(compact = true, narrow = narrow)
            if (items.isNotEmpty()) QueueAction(Icons.Rounded.Checklist, stringResource(if (narrow) Res.string.batch_select_short else Res.string.batch_select)) {
                previous = emptySet()
                selecting = true
            }
        }
    }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        if (maxWidth >= 640.dp) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f)) { summary() }
                actions(false)
            }
        } else Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            actions(this@BoxWithConstraints.maxWidth < 440.dp)
            if (active.size > 1) summary()
        }
    }
    if (failures > 0) BatchNote(stringResource(Res.string.batch_delete_failed, failures))
    if (!selecting) return
    val chosen = items.filter { it.id in confirm }
    if (chosen.isNotEmpty()) {
        val bytes = chosen.sumOf { if (it.status == DownloadStatus.Completed) it.sizeOnDiskBytes else it.downloadedBytes }
        DialogSurface(onDismissRequest = { confirm = emptySet() }, title = if (chosen.size == 1) stringResource(Res.string.batch_delete_one) else stringResource(Res.string.batch_delete, chosen.size)) {
            BatchNote(stringResource(Res.string.batch_delete_hint, formatBytes(bytes)))
            DialogButtons {
                DialogButton(stringResource(Res.string.action_cancel), { confirm = emptySet() })
                DialogButton(stringResource(Res.string.action_delete), {
                    failures = DownloadsRepository.deleteSelected(confirm)
                    confirm = emptySet()
                    selecting = false
                }, style = DialogButtonStyle.Destructive)
            }
        }
    } else {
        val groups = items.groupBy { it.parentMetaId to it.seasonNumber }.map { (_, group) ->
            val first = group.first()
            val name = first.title + (first.seasonNumber?.let { " · " + stringResource(Res.string.episodes_season, it) } ?: "")
            SelectionGroup(name, group.sortedBy { it.episodeNumber }.map {
                val label = if (it.episodeNumber == null) it.title else "S${it.seasonNumber} E${it.episodeNumber} · ${it.episodeTitle.orEmpty()}"
                it.id to (if (group.size == 1 && it.episodeNumber != null) "${it.title} · $label" else label)
            })
        }
        SelectionDialog(stringResource(Res.string.batch_select), items.map { it.id }, previous, groups,
            destructive = true, onClose = { selecting = false }) {
            previous = it
            confirm = it
        }
    }
}
