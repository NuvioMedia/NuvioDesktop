package com.nuvio.app.features.pages

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ViewList
import androidx.compose.material.icons.rounded.GridView
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nuvio.app.core.ui.NuvioLoadingIndicator
import com.nuvio.app.core.ui.NuvioScreen
import com.nuvio.app.core.ui.nuvio
import com.nuvio.app.features.addons.AddonRepository
import com.nuvio.app.features.home.HomeCatalogSection
import com.nuvio.app.features.home.MetaPreview
import com.nuvio.app.features.home.canOpenCatalog
import com.nuvio.app.features.home.components.HomeCatalogRowSection
import com.nuvio.app.features.home.components.HomeEmptyStateCard
import com.nuvio.app.features.home.components.PosterGridRow
import com.nuvio.app.features.home.components.homeSectionHorizontalPaddingForWidth
import com.nuvio.app.features.home.stableKey
import com.nuvio.app.features.watched.WatchedRepository

/** A page other than Home: Movies, TV Shows, Anime or one of the user's own, drawn as rows or as one grid. */
@Composable
fun PageScreen(
    pageId: String,
    modifier: Modifier = Modifier,
    topChromePadding: Dp? = null,
    onCatalogClick: ((HomeCatalogSection) -> Unit)? = null,
    onPosterClick: ((MetaPreview) -> Unit)? = null,
    onPosterLongClick: ((MetaPreview) -> Unit)? = null,
    onEditPage: (() -> Unit)? = null,
    onBrowseAddons: (() -> Unit)? = null,
    showPageChips: Boolean = false,
) {
    val tokens = MaterialTheme.nuvio
    val settings by PagesRepository.settings.collectAsStateWithLifecycle()
    val addonState by AddonRepository.uiState.collectAsStateWithLifecycle()
    val loads by PagesRepository.rows.collectAsStateWithLifecycle()
    val watchedUiState by WatchedRepository.uiState.collectAsStateWithLifecycle()
    val fullyWatchedSeriesKeys by WatchedRepository.fullyWatchedSeriesKeys.collectAsStateWithLifecycle()

    val allRows = remember(pageId, addonState.addons, settings) {
        PagesRepository.rowsFor(pageId, addonState.addons, settings)
    }
    val rows = remember(allRows) { allRows.filterNot { it.hidden } }
    // Only the Animation-genre rows (or nothing) on the Anime page: no anime addon is installed yet.
    val needsAnimeAddon = pageId == BuiltInPages.ANIME && allRows.all { it.key.endsWith(ANIMATION_ROW_SUFFIX) }
    val layout = settings.layoutOf(pageId)
    LaunchedEffect(rows.map { it.definition.cacheKey }) {
        PagesRepository.load(rows.map { it.definition })
    }

    val loaded = rows.mapNotNull { row ->
        (loads[row.definition.cacheKey] as? PageRowLoad.Loaded)?.section
            ?.takeIf { it.items.isNotEmpty() }
            ?.let { row to it }
    }
    val stillLoading = rows.any { loads[it.definition.cacheKey] == null || loads[it.definition.cacheKey] is PageRowLoad.Loading }

    BoxWithConstraints(modifier = modifier.fillMaxSize()) {
        val sidePadding = homeSectionHorizontalPaddingForWidth(maxWidth.value)
        val columns = ((maxWidth - sidePadding * 2) / GridCellWidth).toInt().coerceIn(2, 10)

        NuvioScreen(
            modifier = Modifier.fillMaxSize(),
            horizontalPadding = 0.dp,
            topPadding = topChromePadding,
        ) {
            if (showPageChips) {
                item(key = "page_chips") {
                    PageChips(
                        modifier = Modifier.padding(top = 8.dp),
                        contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = sidePadding),
                    )
                }
            }
            item(key = "page_header") {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = sidePadding, end = sidePadding - 8.dp, top = 8.dp, bottom = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = settings.pageName(pageId),
                        modifier = Modifier.weight(1f),
                        style = MaterialTheme.typography.headlineMedium,
                        fontWeight = FontWeight.Bold,
                        color = tokens.colors.textPrimary,
                    )
                    IconButton(onClick = { PagesRepository.load(rows.map { it.definition }, force = true) }) {
                        Icon(Icons.Rounded.Refresh, contentDescription = "Refresh", tint = tokens.colors.textMuted)
                    }
                    IconButton(
                        onClick = {
                            PagesRepository.setPageView(pageId, if (layout.view == PageView.Rows) PageView.Grid else PageView.Rows)
                        },
                    ) {
                        Icon(
                            imageVector = if (layout.view == PageView.Rows) Icons.Rounded.GridView else Icons.AutoMirrored.Rounded.ViewList,
                            contentDescription = if (layout.view == PageView.Rows) "Show as grid" else "Show as rows",
                            tint = tokens.colors.textMuted,
                        )
                    }
                }
            }

            if (needsAnimeAddon) {
                item(key = "anime_addon_banner") {
                    HomeEmptyStateCard(
                        title = "Get a dedicated anime catalog",
                        message = "You're seeing Animation titles, which mix anime with Western cartoons. " +
                            "Install an anime catalog addon for proper anime catalogs, seasonal charts and genres.",
                        modifier = Modifier.padding(horizontal = sidePadding, vertical = 12.dp),
                        actionLabel = onBrowseAddons?.let { "Install an anime catalog addon" },
                        onActionClick = onBrowseAddons,
                    )
                }
            }

            when {
                rows.isEmpty() && needsAnimeAddon -> Unit

                rows.isEmpty() -> item(key = "page_empty") {
                    val custom = settings.customPages.any { it.id == pageId }
                    HomeEmptyStateCard(
                        title = "Nothing on this page yet",
                        message = if (custom) {
                            "Choose which addons fill this page in Settings › Pages."
                        } else {
                            "None of your addons have catalogs for this page, or they've been turned off for it in Settings › Pages."
                        },
                        modifier = Modifier.padding(horizontal = sidePadding, vertical = 24.dp),
                        actionLabel = onEditPage?.let { "Edit page" },
                        onActionClick = onEditPage,
                    )
                }

                loaded.isEmpty() && stillLoading -> item(key = "page_loading") {
                    Box(Modifier.fillMaxWidth().padding(vertical = 64.dp), contentAlignment = Alignment.Center) {
                        NuvioLoadingIndicator()
                    }
                }

                layout.view == PageView.Grid -> {
                    val merged = loaded.flatMap { it.second.items }.distinctBy { it.stableKey() }
                    val gridRows = merged.chunked(columns)
                    items(gridRows, key = { chunk -> "grid_" + chunk.first().stableKey() }) { chunk ->
                        PosterGridRow(
                            items = chunk,
                            columns = columns,
                            modifier = Modifier.padding(horizontal = sidePadding, vertical = 8.dp),
                            watchedKeys = watchedUiState.watchedKeys,
                            fullyWatchedSeriesKeys = fullyWatchedSeriesKeys,
                            onPosterClick = onPosterClick,
                            onPosterLongClick = onPosterLongClick,
                        )
                    }
                }

                else -> items(loaded, key = { (row, _) -> "row_" + row.key }) { (row, section) ->
                    Column(verticalArrangement = Arrangement.spacedBy(0.dp)) {
                        HomeCatalogRowSection(
                            section = section,
                            title = row.title,
                            landscapeOverride = row.shape.landscapeOverride(),
                            modifier = Modifier.padding(vertical = 10.dp),
                            watchedKeys = watchedUiState.watchedKeys,
                            fullyWatchedSeriesKeys = fullyWatchedSeriesKeys,
                            sectionPadding = sidePadding,
                            onViewAllClick = onCatalogClick
                                ?.takeIf { section.canOpenCatalog(PREVIEW_LIMIT) }
                                ?.let { open -> { open(section.copy(title = row.title)) } },
                            onPosterClick = onPosterClick,
                            onPosterLongClick = onPosterLongClick,
                        )
                    }
                }
            }
        }
    }
}

private val GridCellWidth = 160.dp
private const val PREVIEW_LIMIT = 18
