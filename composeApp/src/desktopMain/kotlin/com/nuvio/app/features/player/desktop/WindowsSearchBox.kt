package com.nuvio.app.features.player.desktop

import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.unit.dp
import com.nuvio.app.TitleBarSearch
import com.nuvio.app.core.ui.NuvioSearchField
import com.nuvio.app.core.ui.NuvioTheme
import com.nuvio.app.features.settings.ThemeSettingsRepository
import kotlin.math.roundToInt
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.compose_search_placeholder
import nuvio.composeapp.generated.resources.settings_search_placeholder
import org.jetbrains.compose.resources.stringResource

@Composable
internal fun WindowsSearchBox(hwnd: Long, search: TitleBarSearch) {
    BoxWithConstraints(
        Modifier.fillMaxWidth().height(WindowsTitleBarHeight),
        contentAlignment = Alignment.Center,
    ) {
        // Leave room on both sides for the caption buttons and window dragging.
        val width = minOf(480.dp, maxWidth * 0.42f, maxWidth - 304.dp)
        if (width < 160.dp) return@BoxWithConstraints
        DisposableEffect(hwnd, search) {
            search.attached = true
            onDispose {
                search.attached = false
                search.focused = false
                if (hwnd != 0L) NativePlayerBridge.setTitleBarSearchBounds(hwnd, 0, 0, 0, 0)
            }
        }
        val focus = LocalFocusManager.current
        val query = search.activeQuery
        val hint = stringResource(
            if (search.openSettingsSearch != null) Res.string.settings_search_placeholder
            else Res.string.compose_search_placeholder
        )
        NuvioTheme(
            appTheme = ThemeSettingsRepository.selectedTheme.collectAsState().value,
            amoled = ThemeSettingsRepository.amoledEnabled.collectAsState().value,
            customThemeColors = ThemeSettingsRepository.customThemeColors.collectAsState().value,
        ) {
            NuvioSearchField(
                value = query.value,
                placeholder = hint,
                compact = true,
                focusRequester = search.focusRequester,
                onValueChange = {
                    query.value = it
                    search.showResults()
                },
                modifier = Modifier.width(width)
                    .onGloballyPositioned {
                        val rect = it.boundsInWindow()
                        if (hwnd != 0L) NativePlayerBridge.setTitleBarSearchBounds(
                            hwnd, rect.left.roundToInt(), rect.top.roundToInt(),
                            rect.right.roundToInt(), rect.bottom.roundToInt(),
                        )
                    }
                    .onFocusChanged {
                        search.focused = it.isFocused
                        if (it.isFocused) search.showResults()
                    }
                    .onPreviewKeyEvent {
                        if (it.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                        when (it.key) {
                            Key.Escape -> {
                                if (query.value.isEmpty()) focus.clearFocus() else query.value = ""
                                true
                            }
                            Key.Enter, Key.NumPadEnter -> {
                                search.showResults()
                                focus.clearFocus()
                                true
                            }
                            else -> false
                        }
                    },
            )
        }
    }
}
