package com.nuvio.app.features.details.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import com.nuvio.app.features.details.MetaDetails
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.details_season_count
import org.jetbrains.compose.resources.pluralStringResource

@Composable
internal fun DesktopStripePlaceholder(modifier: Modifier = Modifier) {
    val colorScheme = MaterialTheme.colorScheme
    Box(
        modifier = modifier.background(
            Brush.linearGradient(
                colors = listOf(
                    colorScheme.surfaceVariant.copy(alpha = 0.48f),
                    colorScheme.background,
                    colorScheme.surfaceVariant.copy(alpha = 0.48f),
                ),
            ),
        ),
    )
}

internal fun desktopYearLabel(meta: MetaDetails): String? =
    meta.releaseInfo
        ?.trim()
        ?.takeIf { it.length >= 4 }
        ?.take(4)

@Composable
internal fun desktopSeasonCountLabel(meta: MetaDetails): String? {
    val seasons = remember(meta.videos) {
        meta.videos.mapNotNull { it.season }.filter { it > 0 }.toSet().size
    }
    if (seasons <= 0) return null
    return pluralStringResource(Res.plurals.details_season_count, seasons, seasons)
}
