package com.nuvio.app.features.pages

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nuvio.app.core.ui.Chip

/**
 * The menu's pages as a strip of chips, for layouts without the desktop sidebar (the top bar and phones), where the
 * pages can't be menu entries of their own. Draws nothing when the menu only has Home.
 */
@Composable
fun PageChips(
    modifier: Modifier = Modifier,
    contentPadding: PaddingValues = PaddingValues(horizontal = 16.dp),
) {
    val settings by remember { PagesRepository.ensureLoaded(); PagesRepository.settings }.collectAsStateWithLifecycle()
    val current by PagesRepository.currentPage.collectAsStateWithLifecycle()
    val pages = settings.menuPages()
    if (pages.size < 2) return
    Row(
        modifier = modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(contentPadding),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        pages.forEach { pageId ->
            Chip(
                label = settings.pageName(pageId),
                selected = pageId == current,
                onClick = { PagesRepository.openPage(pageId) },
            )
        }
    }
}
