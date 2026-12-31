package com.nuvio.app.features.settings

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt

/** Native Slider interaction with the stream-selection timeout's 4dp solid rail and round grip. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun WindowsLinkedSettingsSliderRow(
    title: String,
    value: Int,
    valueText: @Composable (Int) -> String,
    valueRange: IntRange,
    step: Int,
    isTablet: Boolean,
    enabled: Boolean = true,
    description: String? = null,
    constrainValue: (Int) -> Int = { it },
    onValueChange: (Int) -> Unit,
) {
    val lower = valueRange.first.toFloat()
    val upper = valueRange.last.toFloat()
    var dragging by remember { mutableStateOf(false) }
    var cursor by remember { mutableFloatStateOf(value.toFloat()) }
    val steps = calculateSteps(lower, upper, step.toFloat())
    val state = remember(lower, upper, steps) { SliderState(value.toFloat().coerceIn(lower, upper), steps, lower..upper) }
    val interaction = remember { MutableInteractionSource() }
    LaunchedEffect(value, lower, upper) {
        if (!dragging) {
            cursor = value.toFloat().coerceIn(lower, upper)
            state.value = cursor
        }
    }
    val accent = MaterialTheme.colorScheme.primary
    val scheme = MaterialTheme.colorScheme
    val inactive = if (scheme.surface.luminance() < 0.5f) Color(0xFF414242) else scheme.outlineVariant
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    Column(
        modifier = Modifier.fillMaxWidth()
            .padding(horizontal = if (isTablet) 18.dp else 16.dp, vertical = 10.dp)
            .alpha(if (enabled) 1f else 0.55f),
        verticalArrangement = Arrangement.spacedBy(0.dp),
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f).padding(end = 12.dp)) {
                Text(title, style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.Medium)
                if (description != null) {
                    Text(description, style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            ValueBox(text = valueText(cursor.roundToInt().coerceIn(valueRange.first, valueRange.last)))
        }
        Slider(
            state = state,
            interactionSource = interaction,
            onValueChange = { raw: Float ->
                if (enabled) {
                    dragging = true
                    val requested = snapToStep(raw, step.toFloat()).coerceIn(lower, upper).roundToInt()
                    val number = constrainValue(requested).coerceIn(valueRange.first, valueRange.last)
                    cursor = number.toFloat()
                    state.value = cursor
                    if (number != value) onValueChange(number)
                }
            },
            onValueChangeFinished = {
                dragging = false
                val number = constrainValue(cursor.roundToInt()).coerceIn(valueRange.first, valueRange.last)
                cursor = number.toFloat()
                state.value = cursor
                if (enabled && number != value) onValueChange(number)
            },
            enabled = enabled,
            modifier = Modifier.fillMaxWidth().semantics { contentDescription = title },
            thumb = { _: SliderState ->
                Box(Modifier.size(18.dp).background(accent, CircleShape))
            },
            track = { current: SliderState ->
                Canvas(Modifier.fillMaxWidth().height(4.dp)) {
                    val y = size.height / 2f
                    val width = size.width
                    val ratio = if (upper > lower) ((current.value - lower) / (upper - lower)).coerceIn(0f, 1f) else 0f
                    val start = if (rtl) width else 0f
                    val end = if (rtl) width * (1f - ratio) else width * ratio
                    drawLine(inactive, Offset(0f, y), Offset(width, y), size.height, StrokeCap.Round)
                    if (ratio > 0f) drawLine(accent, Offset(start, y), Offset(end, y), size.height, StrokeCap.Round)
                }
            },
        )
    }
}
