package com.nuvio.app.core.ui.jelly

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.unit.constrainWidth
import androidx.compose.ui.unit.constrainHeight
import com.nuvio.app.controller.ControllerFocusZone
import com.nuvio.app.controller.controllerFocusable
import com.nuvio.app.core.ui.nuvioFocusBorder
import kotlin.math.roundToInt
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nuvio.app.core.ui.DesktopNavLabelExpansion
import com.nuvio.app.core.ui.FloatingNavigationItem
import com.nuvio.app.core.ui.accentBrush
import com.nuvio.app.core.ui.gradientMask
import com.nuvio.app.core.ui.nuvio
import com.nuvio.app.core.ui.themePalette
import com.nuvio.app.core.ui.visualNavIndex
import org.jetbrains.compose.resources.painterResource
import kotlin.math.abs

private val JellyTabFocusShape = RoundedCornerShape(50)

private fun jellyTabLabelStyle(compactSize: Boolean, active: Boolean) = TextStyle(
    fontSize = if (compactSize) 12.sp else 13.sp,
    fontWeight = if (active) FontWeight.Bold else FontWeight.Normal,
    textAlign = TextAlign.Center,
)

@Composable
internal fun jellyTabLabelHeight(items: List<FloatingNavigationItem>, compactSize: Boolean): Dp {
    val measurer = rememberTextMeasurer(cacheSize = items.size * 2)
    val normalStyle = jellyTabLabelStyle(compactSize, active = false)
    val boldStyle = jellyTabLabelStyle(compactSize, active = true)
    val height = items.maxOf { item ->
        maxOf(
            measurer.measure(item.label, normalStyle, maxLines = 1).size.height,
            measurer.measure(item.label, boldStyle, maxLines = 1).size.height,
        )
    }
    return with(LocalDensity.current) { height.toDp() }
}

@Composable
internal fun JellyTabRow(
    items: List<FloatingNavigationItem>,
    labelHeight: Dp,
    labelFraction: Float,
    motion: JellyMotion,
    active: Boolean,
    compactSize: Boolean,
    modifier: Modifier,
    horizontalLabels: Boolean = false,
    iconSize: Dp = if (compactSize) 24.dp else 28.dp,
) {
    val tokens = MaterialTheme.nuvio
    val palette = MaterialTheme.themePalette
    val color = if (horizontalLabels && active) tokens.colors.textPrimary else if (active) tokens.colors.accent else tokens.colors.textMuted
    val iconModifier = Modifier.size(if (horizontalLabels) iconSize - 10.dp else iconSize)
        .then(if (active && !horizontalLabels) Modifier.gradientMask(palette.accentBrush()) else Modifier)
    val iconTint = if (active) Color.White else color
    Row(
        modifier = modifier.padding(4.dp).clearAndSetSemantics {},
        verticalAlignment = Alignment.CenterVertically,
    ) {
        items.forEach { item ->
            Box(
                Modifier.weight(1f).fillMaxHeight().graphicsLayer {
                    val scale = if (active) motion.frame.contentScale else 1f
                    scaleX = scale
                    scaleY = scale
                },
                contentAlignment = Alignment.Center,
            ) {
                JellyTabContent(item.label, labelHeight, labelFraction, compactSize, horizontalLabels, iconSize, color, active) {
                    when {
                        item.icon != null -> Icon(item.icon, null, iconModifier, tint = iconTint)
                        item.drawable != null -> Icon(painterResource(item.drawable), null, iconModifier, tint = iconTint)
                    }
                }
            }
        }
    }
}

@Composable
internal fun JellyTabTargets(
    items: List<FloatingNavigationItem>,
    labelHeight: Dp,
    labelFraction: Float,
    motion: JellyMotion,
    compactSize: Boolean,
    modifier: Modifier,
    horizontalLabels: Boolean = false,
    iconSize: Dp = if (compactSize) 24.dp else 28.dp,
    focusIdForIndex: ((Int) -> String)? = null,
) {
    val isRtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    Row(modifier.padding(horizontal = 4.dp).selectableGroup()) {
        items.forEachIndexed { index, item ->
            val visualIndex = visualNavIndex(index, items.size, isRtl)
            val onClick = {
                motion.select(visualIndex)
                item.onClick()
            }
            Box(
                modifier = Modifier.weight(1f).fillMaxHeight()
                    .nuvioFocusBorder(JellyTabFocusShape)
                    // The top bar is driven by the spatial engine; keep it out of Compose's focus
                    // search so Down from a content list cannot land on a nav pill.
                    .focusProperties { canFocus = false }
                    .then(
                        if (focusIdForIndex != null) {
                            Modifier.controllerFocusable(
                                id = focusIdForIndex(index),
                                zone = ControllerFocusZone.Navigation,
                                groupKey = "top_nav",
                                isDefaultFocus = item.selected,
                                shape = JellyTabFocusShape,
                                cornerRadius = 16.dp,
                                selectLabel = item.label,
                                onSelect = onClick,
                            )
                        } else {
                            Modifier
                        },
                    )
                    .selectable(
                        selected = item.selected,
                        role = Role.Tab,
                        interactionSource = null,
                        indication = null,
                        onClick = onClick,
                    )
                    .clearAndSetSemantics {
                        role = Role.Tab
                        selected = item.selected
                        contentDescription = item.label
                        onClick { onClick(); true }
                    },
                contentAlignment = Alignment.Center,
            ) {
                if (item.content != null) {
                    Box(
                        modifier = Modifier.graphicsLayer {
                            val frame = motion.frame
                            val coverage = (1f - abs(frame.position - visualIndex)).coerceIn(0f, 1f)
                            val scale = 1f + (frame.contentScale - 1f) * coverage
                            scaleX = scale
                            scaleY = scale
                        },
                    ) {
                        JellyTabContent(item.label, labelHeight, labelFraction, compactSize, horizontalLabels, iconSize, Color.Transparent, false) {
                            item.content(onClick)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun JellyTabContent(
    label: String,
    labelHeight: Dp,
    labelFraction: Float,
    compactSize: Boolean,
    horizontal: Boolean,
    iconSize: Dp,
    color: Color,
    active: Boolean,
    icon: @Composable () -> Unit,
) {
    val labelStyle = if (horizontal) {
        MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Medium)
    } else {
        jellyTabLabelStyle(compactSize, active)
    }
    val iconContent: @Composable () -> Unit = {
        Box(
            Modifier.size(iconSize).graphicsLayer {
                if (!horizontal) translationY = 2.dp.toPx() * labelFraction
            },
            contentAlignment = Alignment.Center,
        ) { icon() }
    }
    val labelContent: @Composable () -> Unit = {
        Text(
            text = label,
            color = color,
            style = labelStyle,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.alpha(labelFraction)
                .then(
                    if (horizontal) {
                        Modifier
                    } else {
                        Modifier.fillMaxWidth()
                            .wrapContentHeight(Alignment.Top, unbounded = true)
                            .padding(horizontal = 4.dp)
                    },
                ),
        )
    }
    if (horizontal) {
        Layout(
            modifier = Modifier.padding(horizontal = 8.dp).clipToBounds(),
            content = {
                iconContent()
                labelContent()
            },
        ) { measurables, constraints ->
            val iconPlaceable = measurables[0].measure(constraints.copy(minWidth = 0, minHeight = 0))
            val gap = 6.dp.roundToPx()
            val expandedWidth = constraints.maxWidth + (DesktopNavLabelExpansion * (1f - labelFraction)).roundToPx()
            val labelPlaceable = measurables[1].measure(
                constraints.copy(minWidth = 0, minHeight = 0, maxWidth = (expandedWidth - iconPlaceable.width - gap).coerceAtLeast(0)),
            )
            val width = iconPlaceable.width + ((labelPlaceable.width + gap) * labelFraction).roundToInt()
            val height = maxOf(iconPlaceable.height, labelPlaceable.height)
            layout(constraints.constrainWidth(width), constraints.constrainHeight(height)) {
                iconPlaceable.placeRelative(0, (height - iconPlaceable.height) / 2)
                labelPlaceable.placeRelative(iconPlaceable.width + gap, (height - labelPlaceable.height) / 2)
            }
        }
    } else {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            iconContent()
            Box(Modifier.height(labelHeight * labelFraction).fillMaxWidth().clipToBounds()) {
                labelContent()
            }
        }
    }
}
