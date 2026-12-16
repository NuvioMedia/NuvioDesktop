package com.nuvio.app.features.player.desktop

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.WindowPlacement
import androidx.compose.ui.window.WindowState
import com.nuvio.app.core.ui.SolarIcons
import dev.chrisbanes.haze.HazeTint
import dev.chrisbanes.haze.hazeEffect
import dev.chrisbanes.haze.hazeSource
import dev.chrisbanes.haze.rememberHazeState

internal val WindowsTitleBarHeight = 48.dp

internal class TitleBarScroll : NestedScrollConnection {
    private var distance = 0f
    var scrolled by mutableStateOf(false)
        private set

    override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
        // An unconsumed upward scroll means the view has reached the start.
        distance = if (available.y > 0f) 0f else (distance - consumed.y).coerceAtLeast(0f)
        scrolled = distance > 0f
        return Offset.Zero
    }
}

@Composable
internal fun WindowsCaptionBackdrop(enabled: Boolean, content: @Composable () -> Unit) {
    val scroll = remember { TitleBarScroll() }
    val haze = rememberHazeState()
    val opacity by animateFloatAsState(if (enabled && scroll.scrolled) 1f else 0f)
    val blur = enabled && opacity > 0f
    Box(
        Modifier.fillMaxWidth().fillMaxHeight()
            .then(if (enabled) Modifier.nestedScroll(scroll) else Modifier)
            .then(if (blur) Modifier.hazeSource(haze) else Modifier),
    ) { content() }
    if (blur) {
        Box(
            Modifier.fillMaxWidth().height(WindowsTitleBarHeight + 12.dp)
                .hazeEffect(haze) {
                    alpha = opacity
                    blurRadius = 14.dp
                    noiseFactor = 0f
                    backgroundColor = Color(0xFF0D0D0D)
                    tints = listOf(HazeTint(Color.Black.copy(alpha = 0.52f)))
                    mask = Brush.verticalGradient(0f to Color.Black, 0.6f to Color.Black, 1f to Color.Transparent)
                },
        )
    }
}

@Composable
internal fun WindowsTitleBar(hwnd: Long, state: WindowState, search: com.nuvio.app.TitleBarSearch? = null, onClose: () -> Unit) {
    val maximized = state.placement == WindowPlacement.Maximized
    val toggleMaximized = {
        state.placement = if (maximized) WindowPlacement.Floating else WindowPlacement.Maximized
    }
    Row(Modifier.fillMaxWidth().height(WindowsTitleBarHeight)) {
        Box(
            Modifier.weight(1f).fillMaxHeight()
                .onSizeChanged { size ->
                    if (hwnd != 0L) NativePlayerBridge.setTitleBarDragSize(hwnd, size.width, size.height)
                },
        )
        CaptionButton("Minimize", SolarIcons.Subtract) { state.isMinimized = true }
        if (maximized) {
            CaptionButton("Restore", SolarIcons.SquareMultiple, onClick = toggleMaximized)
        } else {
            CaptionButton("Maximize", SolarIcons.Square, onClick = toggleMaximized)
        }
        CaptionButton("Close", SolarIcons.Dismiss, Color(0xFFC42B1C), onClose)
    }
    if (search?.openSearch != null) WindowsSearchBox(hwnd, search)
}

@Composable
private fun CaptionButton(
    label: String,
    glyph: ImageVector,
    hoverColor: Color = Color.White.copy(alpha = 0.14f),
    onClick: () -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    Box(
        Modifier.width(46.dp).fillMaxHeight()
            .background(if (hovered) hoverColor else Color.Transparent)
            .hoverable(interaction)
            .clickable(role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Box(contentAlignment = Alignment.Center) {
            Icon(glyph, null, Modifier.size(16.dp).offset(y = 1.dp), tint = Color.Black.copy(alpha = 0.55f))
            Icon(glyph, label, Modifier.size(16.dp), tint = Color.White)
        }
    }
}
