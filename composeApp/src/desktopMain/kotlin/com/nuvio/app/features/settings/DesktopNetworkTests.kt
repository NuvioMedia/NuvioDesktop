package com.nuvio.app.features.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.nuvio.app.core.ui.nuvio
import com.nuvio.app.features.player.desktop.network.SpeedReport
import com.nuvio.app.features.player.desktop.network.SpeedStage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import nuvio.composeapp.generated.resources.*
import org.jetbrains.compose.resources.stringResource

private typealias Measure = suspend ((SpeedReport) -> Unit) -> Unit

/** The page owns the job; neither opening it nor changing a playback option starts a test. */
private class Measurement {
    var report by mutableStateOf<SpeedReport?>(null)
        private set
    var cancelled by mutableStateOf(false)
        private set
    var running by mutableStateOf(false)
        private set
    private var job: Job? = null

    fun toggle(scope: CoroutineScope, measure: Measure) {
        if (running) {
            job?.cancel()
            return
        }
        report = null
        cancelled = false
        running = true
        job = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                measure { update ->
                    ensureActive()
                    report = update
                }
            } catch (e: CancellationException) {
                cancelled = true
                throw e
            } finally {
                running = false
            }
        }
    }
}

@Composable
internal fun DesktopNetworkTests(
    isTablet: Boolean,
    streamAvailable: Boolean,
    general: Measure,
    lastStream: Measure,
) {
    val scope = rememberCoroutineScope()
    val internet = remember { Measurement() }
    val stream = remember { Measurement() }
    // The in-memory stream can expire while this page stays open.
    val canTestStream = streamAvailable && stream.report?.stage != SpeedStage.NO_STREAM
    SettingsSection(
        title = stringResource(Res.string.settings_desktop_network_tests),
        isTablet = isTablet,
    ) {
        SettingsGroup(isTablet = isTablet) {
            SpeedTestRow(
                title = stringResource(Res.string.settings_desktop_network_general),
                description = stringResource(Res.string.settings_desktop_network_general_decimal_description),
                isTablet = isTablet,
                measurement = internet,
                enabled = !stream.running,
                onClick = { if (!stream.running) internet.toggle(scope, general) },
            )
            SettingsGroupDivider(isTablet)
            SpeedTestRow(
                title = stringResource(Res.string.settings_desktop_network_last),
                description = stringResource(
                    if (canTestStream) Res.string.settings_desktop_network_last_decimal_description
                    else Res.string.settings_desktop_network_no_stream,
                ),
                isTablet = isTablet,
                measurement = stream,
                enabled = canTestStream && !internet.running,
                onClick = { if (canTestStream && !internet.running) stream.toggle(scope, lastStream) },
            )
        }
        Text(
            text = stringResource(Res.string.settings_desktop_network_notice),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.nuvio.colors.textMuted,
            modifier = Modifier.padding(horizontal = if (isTablet) 20.dp else 16.dp, vertical = 8.dp),
        )
    }
}

@Composable
private fun SpeedTestRow(
    title: String,
    description: String,
    isTablet: Boolean,
    measurement: Measurement,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val report = measurement.report
    val running = measurement.running
    SettingsNavigationRow(
        title = title,
        description = description,
        enabled = enabled,
        isTablet = isTablet,
        trailingContent = {
            if (enabled) {
                ValueBox(stringResource(if (running) Res.string.action_cancel else Res.string.settings_desktop_network_start))
            }
        },
        onClick = onClick,
    )
    if (report?.stage == SpeedStage.NO_STREAM || (report == null && !measurement.cancelled && !running)) return

    Column(
        modifier = Modifier.fillMaxWidth()
            .padding(horizontal = if (isTablet) 20.dp else 16.dp)
            .padding(bottom = 16.dp)
            .semantics { liveRegion = LiveRegionMode.Polite },
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        if (running) LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        if (report != null && (report.latencyMs != null || report.downloadMbps != null)) {
            Metric(
                stringResource(Res.string.settings_desktop_network_latency),
                report.latencyMs?.let { "%.1f ms".format(it) }
                    ?: stringResource(Res.string.settings_desktop_network_unavailable),
            )
        }
        report?.downloadMbps?.let { Metric(stringResource(Res.string.settings_desktop_network_download), speed(it)) }
        report?.averageBitrateMbps?.let { Metric(stringResource(Res.string.settings_desktop_network_bitrate), speed(it)) }
        if (report != null && (report.samples.isNotEmpty() ||
                report.stage == SpeedStage.BASELINE || report.stage == SpeedStage.PARALLEL)
        ) {
            StreamPasses(report, running)
        }
        val status = when {
            measurement.cancelled -> Res.string.settings_desktop_network_cancelled
            report?.stage == SpeedStage.LATENCY -> Res.string.settings_desktop_network_testing_latency
            report?.stage == SpeedStage.DOWNLOAD -> Res.string.settings_desktop_network_testing_download
            report?.stage == SpeedStage.UNSUPPORTED -> Res.string.settings_desktop_network_unsupported
            report?.stage == SpeedStage.FAILED -> Res.string.settings_desktop_network_failed
            else -> null
        }
        if (status != null) {
            Text(
                text = stringResource(status),
                color = if (report?.stage == SpeedStage.FAILED) MaterialTheme.colorScheme.error else MaterialTheme.nuvio.colors.textMuted,
                style = MaterialTheme.typography.bodyMedium,
            )
        }
    }
}

@Composable
private fun Metric(label: String, value: String) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.nuvio.colors.textPrimary,
            modifier = Modifier.weight(1f),
        )
        ValueBox(value)
    }
}

private fun speed(mbps: Double): String = "%.1f Mbps".format(mbps)

@Composable
private fun StreamPasses(report: SpeedReport, running: Boolean) {
    val countLabel = stringResource(Res.string.settings_desktop_network_count)
    val chunkLabel = stringResource(Res.string.settings_desktop_network_chunk)
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val wide = maxWidth >= (540 * LocalDensity.current.fontScale).dp
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (wide) {
                PassRow(
                    stringResource(Res.string.settings_desktop_network_mode),
                    countLabel,
                    chunkLabel,
                    stringResource(Res.string.settings_desktop_network_download),
                    header = true,
                )
            }
            // A single chunked connection differs from the unchunked normal download.
            for (parallel in listOf<Int?>(null) + SpeedReport.parallelConnections) {
                val sample = report.samples.firstOrNull {
                    if (parallel == null) it.chunkKiB == null else it.chunkKiB != null && it.connections == parallel
                }
                val mode = stringResource(
                    if (parallel == null) Res.string.settings_desktop_network_normal
                    else Res.string.settings_desktop_network_parallel_mode,
                )
                val count = (sample?.connections ?: parallel ?: 1).toString()
                val chunk = if (parallel == null) "—" else networkChunkLabel(sample?.chunkKiB ?: SpeedReport.chunkKiB)
                val measuring = if (parallel == null) {
                    report.stage == SpeedStage.BASELINE
                } else {
                    report.stage == SpeedStage.PARALLEL && report.testingConnections == parallel
                }
                val result = when {
                    sample != null -> sample.mbps?.let(::speed) ?: stringResource(Res.string.settings_desktop_network_unavailable)
                    running && measuring -> stringResource(Res.string.settings_desktop_network_testing)
                    else -> "—"
                }
                if (wide) {
                    PassRow(mode, count, chunk, result)
                } else {
                    Column {
                        Metric(mode, result)
                        Text(
                            text = "$countLabel: $count  ·  $chunkLabel: $chunk",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.nuvio.colors.textMuted,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun PassRow(mode: String, count: String, chunk: String, value: String, header: Boolean = false) {
    val colors = MaterialTheme.nuvio.colors
    val style = if (header) MaterialTheme.typography.labelMedium else MaterialTheme.typography.bodyMedium
    val color = if (header) colors.textMuted else colors.textPrimary
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(mode, Modifier.weight(1f), color = color, style = style)
        Text(count, Modifier.weight(1.4f), color = color, style = style)
        Text(chunk, Modifier.weight(1f), color = color, style = style)
        Text(
            text = value,
            modifier = Modifier.weight(1.4f),
            color = if (header) color else colors.accent,
            style = style,
            textAlign = TextAlign.End,
        )
    }
}
