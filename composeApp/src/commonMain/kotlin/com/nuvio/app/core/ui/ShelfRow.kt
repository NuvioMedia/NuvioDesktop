package com.nuvio.app.core.ui

import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.gestures.scrollable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.nuvio.app.controller.rememberIsControllerNavigationActive
import com.nuvio.app.isDesktop
import kotlinx.coroutines.launch
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.action_next
import nuvio.composeapp.generated.resources.action_previous
import org.jetbrains.compose.resources.stringResource

@Composable
internal fun ShelfRow(
    state: LazyListState,
    modifier: Modifier,
    contentPadding: PaddingValues,
    horizontalArrangement: Arrangement.Horizontal,
    showScrollbar: Boolean = false,
    content: LazyListScope.() -> Unit,
) {
    val row: @Composable () -> Unit = {
        LazyRow(
            state = state,
            modifier = modifier.nuvioDesktopDragScroll(state),
            contentPadding = contentPadding,
            horizontalArrangement = horizontalArrangement,
            content = content,
        )
    }
    if (!isDesktop) {
        row()
        return
    }

    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val scope = rememberCoroutineScope()
    Column {
        Box(Modifier.fillMaxWidth().hoverable(interaction)) {
            row()
            if (hovered && !rememberIsControllerNavigationActive()) {
                val page: (Boolean) -> Unit = { forward ->
                    val layout = state.layoutInfo
                    val width = layout.viewportSize.width - layout.beforeContentPadding - layout.afterContentPadding
                    val step = width.coerceAtLeast(1) * if (forward) 0.9f else -0.9f
                    scope.launch { state.animateScrollBy(step, tween(240)) }
                }
                Box(Modifier.matchParentSize().padding(horizontal = 8.dp)) {
                    if (state.canScrollBackward) ShelfArrow(state, forward = false, onPage = page)
                    if (state.canScrollForward) ShelfArrow(state, forward = true, onPage = page)
                }
            }
        }
        if (showScrollbar && (state.canScrollBackward || state.canScrollForward)) {
            DesktopHorizontalScrollbar(state, Modifier.fillMaxWidth().padding(top = 8.dp))
        }
    }
}

@Composable
private fun BoxScope.ShelfArrow(state: LazyListState, forward: Boolean, onPage: (Boolean) -> Unit) {
    NuvioIconActionButton(
        icon = if (forward) {
            Icons.AutoMirrored.Rounded.KeyboardArrowRight
        } else {
            Icons.AutoMirrored.Rounded.KeyboardArrowLeft
        },
        contentDescription = stringResource(if (forward) Res.string.action_next else Res.string.action_previous),
        modifier = Modifier
            .align(if (forward) Alignment.CenterEnd else Alignment.CenterStart)
            .size(40.dp)
            .focusProperties { canFocus = false }
            .scrollable(
                state = state,
                orientation = Orientation.Horizontal,
                reverseDirection = LocalLayoutDirection.current == LayoutDirection.Ltr,
            )
            .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.94f), CircleShape),
        tint = MaterialTheme.colorScheme.onSurface,
        onClick = { onPage(forward) },
    )
}
