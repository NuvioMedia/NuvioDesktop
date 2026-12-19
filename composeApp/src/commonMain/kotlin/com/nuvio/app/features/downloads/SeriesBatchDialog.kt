package com.nuvio.app.features.downloads

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nuvio.app.core.ui.*
import com.nuvio.app.features.addons.AddonRepository
import com.nuvio.app.features.debrid.DebridStreamResolution
import com.nuvio.app.features.details.MetaDetails
import com.nuvio.app.features.details.MetaVideo
import com.nuvio.app.features.details.MetaDetailsRepository
import com.nuvio.app.features.home.MetaPreview
import kotlinx.coroutines.CancellationException
import com.nuvio.app.features.details.components.DetailSecondaryAction
import com.nuvio.app.features.p2p.P2pConsentDialog
import com.nuvio.app.features.p2p.P2pSettingsRepository
import com.nuvio.app.features.streams.InstalledStreamAddonTarget
import com.nuvio.app.features.watchprogress.CurrentDateProvider
import nuvio.composeapp.generated.resources.*
import org.jetbrains.compose.resources.stringResource

internal val titleDownloadsEnabled: Boolean
    get() = com.nuvio.app.isDesktop && com.nuvio.app.core.build.AppFeaturePolicy.downloadsEnabled &&
        P2pSettingsRepository.isVisible

@Composable
internal fun downloadActionLabel(type: String, series: Boolean = type.equals("series", true)) =
    stringResource(when {
        series -> Res.string.batch_series
        type.equals("movie", true) -> Res.string.batch_movie
        else -> Res.string.batch_download
    })

@Composable
internal fun PosterDownloadDialog(preview: MetaPreview, close: () -> Unit) {
    var retry by remember { mutableIntStateOf(0) }
    var failed by remember(retry) { mutableStateOf(false) }
    var details by remember(preview) { mutableStateOf(MetaDetailsRepository.peek(preview.type, preview.id)) }
    LaunchedEffect(preview, retry) {
        if (details != null) return@LaunchedEffect
        val loaded = try {
            MetaDetailsRepository.fetch(preview.type, preview.id)
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: Exception) {
            null
        }
        details = loaded ?: if (!preview.type.equals("series", true)) {
            MetaDetails(preview.id, preview.type, preview.name, poster = preview.poster, background = preview.banner)
        } else null
        failed = details == null
    }
    val title = details
    if (title != null) {
        BatchDialog(title, close, entireSeries = true)
    } else DialogSurface(onDismissRequest = close, title = preview.name) {
        BatchNote(stringResource(if (failed) Res.string.batch_load_error else Res.string.batch_loading))
        DialogButtons {
            DialogButton(stringResource(Res.string.action_cancel), close)
            if (failed) DialogButton(stringResource(Res.string.action_retry), { retry++ })
        }
    }
}

@Composable
internal fun rememberTitleDownloadAction(meta: MetaDetails): DetailSecondaryAction? {
    if (!titleDownloadsEnabled) return null
    var open by remember(meta.id) { mutableStateOf(false) }
    val progress by SeriesBatch.progress.collectAsStateWithLifecycle()
    if (open) {
        val close = { open = false }
        BatchDialog(meta, close)
    }
    return DetailSecondaryAction(
        label = downloadActionLabel(meta.type, meta.hasEpisodes),
        icon = Icons.Rounded.Download,
        isActive = progress?.running == true && progress?.meta?.id == meta.id,
        onClick = { open = true },
    )
}

@Composable
internal fun BatchChoice(title: String, key: String, options: List<NuvioDropdownOption>, select: (String) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(title, Modifier.weight(0.34f), style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.nuvio.colors.textSecondary)
        NuvioDropdownChip(
            title = title,
            label = options.firstOrNull { it.key == key }?.label.orEmpty(),
            selectedKey = key,
            options = options,
            enabled = options.size > 1,
            onSelected = { select(it.key) },
            modifier = Modifier.weight(0.66f),
            fillWidth = true,
        )
    }
}

@Composable
internal fun ResolutionChoice(
    resolution: DebridStreamResolution?,
    preview: DebridStreamResolution? = null,
    select: (DebridStreamResolution?) -> Unit,
) {
    val highest = stringResource(Res.string.batch_highest)
    val label = preview?.takeIf { it.value > 0 }?.let { "$highest · ${it.label}" } ?: highest
    val options = listOf(NuvioDropdownOption("auto", label)) +
        DebridStreamResolution.defaultOrder.filter { it.value > 0 }.map {
            NuvioDropdownOption(it.name, if (it.value == 2160) "4K · 2160p" else it.label)
        }
    BatchChoice(stringResource(Res.string.batch_resolution), resolution?.name ?: "auto", options) {
        select(if (it == "auto") null else DebridStreamResolution.valueOf(it))
    }
}

@Composable
internal fun ProviderChoice(
    providers: List<InstalledStreamAddonTarget>,
    id: String?,
    title: String = stringResource(Res.string.batch_provider),
    select: (String?) -> Unit,
) {
    // Use transient keys in UI controls. Instance IDs may contain private manifest URLs.
    val options = listOf(NuvioDropdownOption("auto", stringResource(Res.string.batch_auto))) +
        providers.mapIndexed { index, addon -> NuvioDropdownOption(index.toString(), addon.addonName) }
    val index = providers.indexOfFirst { it.addonId == id }
    val unavailable = id != null && index < 0
    val visible = if (unavailable) options + NuvioDropdownOption("missing", stringResource(Res.string.batch_unavailable)) else options
    val selected = if (unavailable) "missing" else if (index < 0) "auto" else index.toString()
    BatchChoice(title, selected, visible) {
        if (it == "missing") return@BatchChoice
        select(it.toIntOrNull()?.let { position -> providers[position].addonId })
    }
}

@Composable
internal fun BatchNote(text: String) {
    Text(text, style = MaterialTheme.nuvioTypeScale.bodySm, color = MaterialTheme.nuvio.colors.textSecondary)
}

@Composable
internal fun BatchDialog(meta: MetaDetails, close: () -> Unit, only: MetaVideo? = null, entireSeries: Boolean = false) {
    val standalone = only == null && !meta.hasEpisodes
    val episodes = remember(meta, only) { only?.let { listOf(it) } ?: meta.downloadTargets(CurrentDateProvider.todayIsoDate()) }
    val seasons = remember(episodes) { episodes.mapNotNull { it.season }.distinct() }
    var season by remember { mutableStateOf(if (entireSeries && seasons.any { it > 0 }) null else seasons.firstOrNull { it > 0 } ?: seasons.firstOrNull()) }
    val selected = remember(episodes, season) { episodes.forBatchSeason(season) }
    val downloads by remember {
        DownloadsRepository.ensureLoaded()
        DownloadsRepository.uiState
    }.collectAsStateWithLifecycle()
    val active by SeriesBatch.progress.collectAsStateWithLifecycle()
    val waiting by SeriesBatch.backlog.collectAsStateWithLifecycle()
    val available = remember(selected, downloads, active, waiting) {
        val keys = downloads.items.filter { it.parentMetaId == meta.id }.mapTo(mutableSetOf()) { it.episodeKey() }
        (listOfNotNull(active) + waiting).filter { it.meta.id == meta.id }.forEach { plan ->
            plan.episodes.drop(plan.cursor).mapTo(keys) { it.episodeKey() }
        }
        selected.filterNot { it.episodeKey() in keys }
    }
    var excluded by remember(season) { mutableStateOf(emptySet<String>()) }
    var choosing by remember { mutableStateOf(false) }
    val pending = remember(available, excluded) { available.filterNot { it.id in excluded } }
    val addons by AddonRepository.uiState.collectAsStateWithLifecycle()
    val providers = remember(pending, addons) {
        pending.asSequence().map { batchProviders(meta.type, it.id) }.firstOrNull { it.isNotEmpty() }.orEmpty()
    }
    var providerId by remember(meta.id) { mutableStateOf<String?>(null) }
    LaunchedEffect(providers) {
        if (providers.isNotEmpty() && providers.none { it.addonId == providerId }) providerId = null
    }
    var resolution by remember(meta.id) { mutableStateOf<DebridStreamResolution?>(null) }
    val settings by remember {
        P2pSettingsRepository.ensureLoaded()
        P2pSettingsRepository.uiState
    }.collectAsStateWithLifecycle()
    var consent by remember { mutableStateOf(false) }
    if (choosing) {
        SelectionDialog(stringResource(Res.string.batch_pick), available.map { it.id },
            pending.mapTo(mutableSetOf()) { it.id }, available.groupBy { it.season }.map { (s, videos) ->
                SelectionGroup(stringResource(Res.string.episodes_season, s ?: 0),
                    videos.map { it.id to "${it.episode}. ${it.title}" })
            }, onClose = { choosing = false }) { selection ->
                excluded = available.map { it.id }.toSet() - selection
                choosing = false
            }
        return
    }
    if (consent) {
        P2pConsentDialog(
            onEnableP2p = {
                P2pSettingsRepository.setP2pEnabled(true)
                consent = false
            },
            onDismiss = { consent = false },
        )
        return
    }
    val warning = when {
        selected.isEmpty() -> if (standalone) Res.string.batch_unavailable_title else Res.string.batch_empty
        available.isEmpty() -> if (standalone) Res.string.batch_in_library else Res.string.batch_existing
        pending.isEmpty() -> Res.string.batch_pick_one
        providers.isEmpty() && pending.none { it.inlineTorrents(emptySet()).isNotEmpty() } -> Res.string.batch_no_provider
        else -> null
    }
    DialogSurface(onDismissRequest = close) {
        Text(meta.name, style = MaterialTheme.typography.titleLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
        Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(14.dp)) {
            if (only == null && seasons.isNotEmpty()) {
                val options = buildList {
                    if (seasons.any { it > 0 }) add(NuvioDropdownOption("all", stringResource(Res.string.batch_all)))
                    for (number in seasons) {
                        val name = if (number == 0) stringResource(Res.string.episodes_specials)
                        else stringResource(Res.string.episodes_season, number)
                        add(NuvioDropdownOption(number.toString(), name))
                    }
                }
                BatchChoice(stringResource(Res.string.batch_scope), season?.toString() ?: "all", options) {
                    season = it.toIntOrNull()
                }
            }
            if (only != null) BatchNote("S${only.season} E${only.episode} · ${only.title}")
            else if (!standalone && available.isNotEmpty()) {
                NuvioActionLabel(stringResource(Res.string.batch_pick) + " · ${pending.size}/${available.size}") { choosing = true }
            }
            if (warning == null) {
                val first = pending.first()
                val used = downloads.items.usedFiles(meta.id)
                var sample by remember(first.id, providers, settings.p2pEnabled, used) {
                    mutableStateOf(emptyList<ProviderResult>())
                }
                LaunchedEffect(first.id, providers, settings.p2pEnabled, used) {
                    if (!settings.p2pEnabled) return@LaunchedEffect
                    kotlinx.coroutines.delay(350)
                    sample = searchProviders(meta.type, first.id, providers, null, used) + first.inlineTorrents(used)
                }
                val preview = remember(sample, resolution, providerId) { sample.pickSource(resolution, providerId) }
                ResolutionChoice(resolution, if (resolution == null) preview?.resolution else null) { resolution = it }
                ProviderChoice(providers, providerId) { providerId = it }
                SpeedChoice()
                StorageEstimate(pending, resolution, preview)
            }
            BatchNote(stringResource(warning ?: when {
                providerId != null -> Res.string.batch_manual_hint
                standalone -> Res.string.batch_title_hint
                else -> Res.string.batch_auto_hint
            }))
        }
        DialogButtons {
            DialogButton(stringResource(Res.string.action_cancel), close)
            if (warning == null && !settings.p2pEnabled) {
                DialogButton(stringResource(Res.string.batch_p2p), { consent = true }, style = DialogButtonStyle.Primary)
            } else {
                DialogButton(
                    text = if (standalone || only != null) stringResource(Res.string.batch_download)
                    else stringResource(Res.string.batch_count, pending.size),
                    enabled = warning == null,
                    style = DialogButtonStyle.Primary,
                    onClick = {
                        SeriesBatch.start(BatchProgress(meta, pending, resolution, providerId))
                        close()
                    },
                )
            }
        }
    }
}
