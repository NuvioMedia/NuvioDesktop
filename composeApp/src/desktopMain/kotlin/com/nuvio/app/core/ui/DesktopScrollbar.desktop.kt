package com.nuvio.app.core.ui

import androidx.compose.foundation.HorizontalScrollbar
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.ScrollbarStyle
import androidx.compose.foundation.VerticalScrollbar
import androidx.compose.foundation.layout.recalculateWindowInsets
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.rememberScrollbarAdapter
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp

@Composable
internal actual fun DesktopHorizontalScrollbar(state: LazyListState, modifier: Modifier) {
    HorizontalScrollbar(
        adapter = rememberScrollbarAdapter(state),
        modifier = modifier,
        style = nuvioDesktopScrollbarStyle(null),
    )
}

@Composable
internal actual fun NuvioDesktopVerticalScrollbar(
    state: LazyListState,
    modifier: Modifier,
    backgroundColor: Color?,
) {
    VerticalScrollbar(
        // A density change resizes items without necessarily changing the list's pixel width.
        adapter = remember(state, LocalDensity.current) { MeasuredLazyListScrollbarAdapter(state) },
        modifier = modifier.recalculateWindowInsets().statusBarsPadding(),
        style = nuvioDesktopScrollbarStyle(backgroundColor),
    )
}

@Composable
internal actual fun NuvioDesktopVerticalScrollbar(
    state: LazyGridState,
    modifier: Modifier,
    backgroundColor: Color?,
) {
    VerticalScrollbar(
        adapter = rememberScrollbarAdapter(state),
        modifier = modifier.recalculateWindowInsets().statusBarsPadding(),
        style = nuvioDesktopScrollbarStyle(backgroundColor),
    )
}

@Composable
internal actual fun NuvioDesktopVerticalScrollbar(
    state: ScrollState,
    modifier: Modifier,
    backgroundColor: Color?,
) {
    VerticalScrollbar(
        adapter = rememberScrollbarAdapter(state),
        modifier = modifier.recalculateWindowInsets().statusBarsPadding(),
        style = nuvioDesktopScrollbarStyle(backgroundColor),
    )
}

private val DesktopScrollbarShape = RoundedCornerShape(100)

@Composable
private fun nuvioDesktopScrollbarStyle(backgroundColor: Color?): ScrollbarStyle {
    val colorScheme = MaterialTheme.colorScheme
    val onSurfaceVariant = colorScheme.onSurfaceVariant
    val primary = colorScheme.primary
    return androidx.compose.runtime.remember(backgroundColor, onSurfaceVariant, primary) {
        val adaptiveThumbColor = backgroundColor?.let { color ->
            if (color.luminance() > EqualBlackWhiteContrastLuminance) Color.Black else Color.White
        }
        ScrollbarStyle(
            minimalHeight = 48.dp,
            thickness = 6.dp,
            shape = DesktopScrollbarShape,
            hoverDurationMillis = 180,
            unhoverColor = adaptiveThumbColor?.copy(alpha = 0.72f)
                ?: onSurfaceVariant.copy(alpha = 0.34f),
            hoverColor = adaptiveThumbColor?.copy(alpha = 0.94f)
                ?: primary.copy(alpha = 0.78f),
        )
    }
}

private const val EqualBlackWhiteContrastLuminance = 0.179f
