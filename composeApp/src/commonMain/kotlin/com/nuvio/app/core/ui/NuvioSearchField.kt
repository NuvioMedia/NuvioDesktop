package com.nuvio.app.core.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.nuvio.app.core.ui.SolarIcons
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.compose_search_clear
import org.jetbrains.compose.resources.stringResource

@Composable
internal fun NuvioSearchField(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    modifier: Modifier = Modifier,
    compact: Boolean = false,
    focusRequester: FocusRequester = remember { FocusRequester() },
) {
    val colors = MaterialTheme.nuvio.colors
    val interaction = remember { MutableInteractionSource() }
    val hovered = interaction.collectIsHoveredAsState().value
    val focused = interaction.collectIsFocusedAsState().value
    val shape = RoundedCornerShape(NuvioTokens.Radius.xl)
    // Bound contrast even over bright artwork or a custom theme.
    val surface = colors.surfaceCard.copy(alpha = 1f).takeIf { it.luminance() <= 0.025f } ?: Color(0xFF1B1E22)
    val outline = when {
        focused -> colors.borderFocus.takeIf { it.luminance() >= 0.65f } ?: Color.White
        hovered -> Color(0xFFB8BEC5)
        else -> Color(0xFF80868E)
    }
    val style = if (compact) MaterialTheme.typography.bodyMedium else MaterialTheme.typography.bodyLarge
    BasicTextField(
        value = value,
        onValueChange = onValueChange,
        singleLine = true,
        interactionSource = interaction,
        textStyle = style.copy(color = colors.textPrimary, textDirection = TextDirection.Content),
        cursorBrush = SolidColor(outline),
        modifier = modifier.fillMaxWidth().height(if (compact) 36.dp else 56.dp)
            .semantics { contentDescription = placeholder }
            .focusRequester(focusRequester)
            .hoverable(interaction)
            .background(surface, shape)
            .border(if (focused) 2.dp else 1.dp, outline, shape),
        decorationBox = { input ->
            Row(Modifier.padding(start = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(SolarIcons.Search, null, Modifier.size(if (compact) 20.dp else 24.dp), tint = colors.textMuted)
                Box(Modifier.weight(1f).padding(horizontal = 10.dp), contentAlignment = Alignment.CenterStart) {
                    if (value.isEmpty()) {
                        BasicText(placeholder, style = style.copy(color = colors.textSecondary),
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    input()
                }
                if (value.isNotEmpty()) {
                    Icon(
                        SolarIcons.Dismiss, stringResource(Res.string.compose_search_clear),
                        Modifier.padding(end = 3.dp).size(if (compact) 30.dp else 48.dp)
                            .clip(RoundedCornerShape(50)).clickable {
                                onValueChange("")
                                focusRequester.requestFocus()
                            }.padding(if (compact) 6.dp else 12.dp),
                        tint = colors.textSecondary,
                    )
                }
            }
        },
    )
}
