package com.nuvio.app.features.settings

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Sort
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.DragIndicator
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.LockOpen
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nuvio.app.core.i18n.localizedMediaTypeLabel
import com.nuvio.app.core.ui.Chip
import com.nuvio.app.core.ui.NuvioDropdownChip
import com.nuvio.app.core.ui.NuvioDropdownOption
import com.nuvio.app.core.ui.nuvio
import com.nuvio.app.features.addons.AddonRepository
import com.nuvio.app.features.addons.ManagedAddon
import com.nuvio.app.features.addons.enabledAddons
import com.nuvio.app.features.pages.BuiltInPages
import com.nuvio.app.features.pages.PageRow
import com.nuvio.app.features.pages.PageView
import com.nuvio.app.features.pages.PagesRepository
import com.nuvio.app.features.pages.PagesSettings
import com.nuvio.app.features.pages.RowShape
import com.nuvio.app.features.pages.showsOnPage
import sh.calvin.reorderable.ReorderableCollectionItemScope
import sh.calvin.reorderable.ReorderableItem
import sh.calvin.reorderable.rememberReorderableLazyListState

// Settings › Pages: the menu (which pages, in what order), the user's own pages, which addons fill each page, and each
// page's rows — order, shown/hidden, names, Poster vs Card, locks — plus Rows vs Grid. Ported from Mevio's page editor.

internal fun LazyListScope.pagesSettingsContent(
    isTablet: Boolean,
    onHomescreenClick: () -> Unit,
) {
    item(key = "pages_settings") {
        PagesSettingsBody(isTablet = isTablet, onHomescreenClick = onHomescreenClick)
    }
}

@Composable
private fun PagesSettingsBody(isTablet: Boolean, onHomescreenClick: () -> Unit) {
    val settings by remember { PagesRepository.ensureLoaded(); PagesRepository.settings }.collectAsStateWithLifecycle()
    val addonState by AddonRepository.uiState.collectAsStateWithLifecycle()
    val addons = addonState.addons.enabledAddons().filter { it.manifest != null }
    var editing by remember { mutableStateOf(BuiltInPages.MOVIE) }
    if (editing !in settings.allPagesInOrder()) editing = BuiltInPages.MOVIE

    Column(verticalArrangement = Arrangement.spacedBy(24.dp)) {
        SettingsSection(title = "Menu", isTablet = isTablet) {
            MenuEditor(isTablet = isTablet, settings = settings, editing = editing, onEdit = { editing = it })
        }

        SettingsSection(title = "Edit page", isTablet = isTablet) {
            PagePicker(settings = settings, editing = editing, onEdit = { editing = it })
        }

        val custom = settings.customPages.firstOrNull { it.id == editing }
        if (custom != null) {
            SettingsSection(title = "Page", isTablet = isTablet) {
                CustomPageEditor(isTablet = isTablet, pageId = custom.id, name = custom.name, addons = addons, chosen = custom.addons, types = custom.rowTypes)
            }
        } else {
            SettingsSection(title = "Addons on ${settings.pageName(editing)}", isTablet = isTablet) {
                BuiltInAddonsEditor(isTablet = isTablet, pageId = editing, settings = settings, addons = addons)
            }
        }

        if (editing == BuiltInPages.HOME) {
            SettingsSection(title = "Rows", isTablet = isTablet) {
                SettingsGroup(isTablet = isTablet) {
                    SettingsNavigationRow(
                        title = "Arrange Home rows",
                        description = "Home keeps its own row order, names and hero sources in Home Layout.",
                        isTablet = isTablet,
                        onClick = onHomescreenClick,
                    )
                }
            }
        } else {
            SettingsSection(title = "Look", isTablet = isTablet) {
                PageLookEditor(isTablet = isTablet, pageId = editing, settings = settings)
            }
            val rows = PagesRepository.rowsFor(editing, addonState.addons, settings)
            SettingsSection(
                title = "Rows",
                isTablet = isTablet,
                actions = {
                    TextButton(onClick = { PagesRepository.resetPage(editing) }) { Text("Reset") }
                },
            ) {
                RowsEditor(isTablet = isTablet, pageId = editing, rows = rows)
            }
        }
    }
}

// ── Menu ──────────────────────────────────────────────────────────────────────────────────────────────────────────

@Composable
private fun MenuEditor(isTablet: Boolean, settings: PagesSettings, editing: String, onEdit: (String) -> Unit) {
    val tokens = MaterialTheme.nuvio
    val pages = settings.allPagesInOrder()
    var newName by remember { mutableStateOf("") }

    SettingsGroup(isTablet = isTablet) {
        SettingsSwitchRow(
            title = "Split",
            description = if (settings.splitPages) {
                "Movies, TV Shows and Anime have pages of their own in the menu, beside Home."
            } else {
                "One Home with everything on it, as Nuvio. Switch on to split it into Movies, TV Shows and Anime."
            },
            checked = settings.splitPages,
            isTablet = isTablet,
            onCheckedChange = PagesRepository::setSplitPages,
        )
        pages.forEachIndexed { index, pageId ->
            SettingsGroupDivider(isTablet = isTablet)
            val hidden = settings.isMenuHidden(pageId)
            val unsplit = !settings.splitPages && pageId in BuiltInPages.split
            val custom = !BuiltInPages.isBuiltIn(pageId)
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = if (isTablet) 20.dp else 16.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        text = settings.pageName(pageId),
                        style = MaterialTheme.typography.bodyLarge,
                        fontWeight = if (pageId == editing) FontWeight.Bold else FontWeight.SemiBold,
                        color = if (hidden) tokens.colors.textMuted else tokens.colors.textPrimary,
                    )
                    Text(
                        text = when {
                            unsplit -> "In the menu when Split is on"
                            hidden -> "Hidden from the menu"
                            custom -> "Your page"
                            else -> "Built in"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = tokens.colors.textMuted,
                    )
                }
                SmallIcon(Icons.Rounded.KeyboardArrowUp, "Move up", enabled = index > 0) { PagesRepository.moveMenuPage(index, index - 1) }
                SmallIcon(Icons.Rounded.KeyboardArrowDown, "Move down", enabled = index < pages.lastIndex) { PagesRepository.moveMenuPage(index, index + 1) }
                SmallIcon(Icons.Rounded.Edit, "Edit page") { onEdit(pageId) }
                if (pageId != BuiltInPages.HOME && !unsplit) {
                    SmallIcon(
                        if (hidden) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                        if (hidden) "Show in menu" else "Hide from menu",
                    ) { PagesRepository.setMenuHidden(pageId, !hidden) }
                }
                if (custom) {
                    SmallIcon(Icons.Rounded.DeleteOutline, "Delete page") { PagesRepository.deleteCustomPage(pageId) }
                }
            }
        }
        SettingsGroupDivider(isTablet = isTablet)
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = if (isTablet) 20.dp else 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OutlinedTextField(
                value = newName,
                onValueChange = { newName = it },
                modifier = Modifier.weight(1f),
                singleLine = true,
                placeholder = { Text("New page name, e.g. Kids, Documentaries") },
                colors = fieldColors(),
            )
            TextButton(
                enabled = newName.isNotBlank(),
                onClick = {
                    onEdit(PagesRepository.addCustomPage(newName))
                    newName = ""
                },
            ) {
                Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(4.dp))
                Text("Add page")
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PagePicker(settings: PagesSettings, editing: String, onEdit: (String) -> Unit) {
    FlowRow(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        settings.allPagesInOrder().forEach { pageId ->
            Chip(label = settings.pageName(pageId), selected = pageId == editing, onClick = { onEdit(pageId) })
        }
    }
}

// ── Addons ────────────────────────────────────────────────────────────────────────────────────────────────────────

@Composable
private fun BuiltInAddonsEditor(isTablet: Boolean, pageId: String, settings: PagesSettings, addons: List<ManagedAddon>) {
    SettingsGroup(isTablet = isTablet) {
        if (addons.isEmpty()) {
            HintText("Install an addon with catalogs to fill this page.", isTablet)
        }
        addons.forEachIndexed { index, addon ->
            if (index > 0) SettingsGroupDivider(isTablet = isTablet)
            val id = addon.manifest!!.id
            CheckRow(
                isTablet = isTablet,
                title = addon.displayTitle,
                subtitle = catalogSummary(addon),
                checked = showsOnPage(settings.addonPages, id, pageId),
                onCheckedChange = { PagesRepository.setAddonOnPage(id, pageId, it) },
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CustomPageEditor(
    isTablet: Boolean,
    pageId: String,
    name: String,
    addons: List<ManagedAddon>,
    chosen: List<String>,
    types: List<String>,
) {
    val tokens = MaterialTheme.nuvio
    SettingsGroup(isTablet = isTablet) {
        OutlinedTextField(
            value = name,
            onValueChange = { PagesRepository.renameCustomPage(pageId, it) },
            modifier = Modifier.fillMaxWidth().padding(horizontal = if (isTablet) 20.dp else 16.dp, vertical = 12.dp),
            singleLine = true,
            label = { Text("Page name") },
            colors = fieldColors(),
        )
        SettingsGroupDivider(isTablet = isTablet)
        HintText("Only the addons ticked here fill this page.", isTablet)
        addons.forEach { addon ->
            val id = addon.manifest!!.id
            CheckRow(
                isTablet = isTablet,
                title = addon.displayTitle,
                subtitle = catalogSummary(addon),
                checked = id in chosen,
                onCheckedChange = { PagesRepository.setCustomPageAddon(pageId, id, it) },
            )
        }
        val available = addons.filter { it.manifest!!.id in chosen }
            .flatMap { addon -> addon.manifest!!.catalogs.map { it.type } }
            .distinct()
        if (available.size > 1) {
            SettingsGroupDivider(isTablet = isTablet)
            Column(Modifier.padding(horizontal = if (isTablet) 20.dp else 16.dp, vertical = 12.dp)) {
                Text("Kinds of rows", style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold, color = tokens.colors.textPrimary)
                Text("None picked keeps every kind.", style = MaterialTheme.typography.bodySmall, color = tokens.colors.textMuted)
                FlowRow(
                    modifier = Modifier.padding(top = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    available.forEach { type ->
                        Chip(
                            label = localizedMediaTypeLabel(type),
                            selected = type in types,
                            onClick = { PagesRepository.setCustomPageType(pageId, type, type !in types) },
                        )
                    }
                }
            }
        }
    }
}

// ── Look ──────────────────────────────────────────────────────────────────────────────────────────────────────────

@Composable
private fun PageLookEditor(isTablet: Boolean, pageId: String, settings: PagesSettings) {
    val layout = settings.layoutOf(pageId)
    SettingsGroup(isTablet = isTablet) {
        SettingsChipRow(
            title = "Cards",
            description = "Poster is the tall cover; Card is the wide backdrop. Auto follows each addon and your poster settings. A row's own choice wins.",
            isTablet = isTablet,
        ) {
            RowShape.entries.forEach { shape ->
                Chip(label = shape.label(), selected = layout.cardShape == shape, onClick = { PagesRepository.setPageShape(pageId, shape) })
            }
        }
        SettingsGroupDivider(isTablet = isTablet)
        SettingsChipRow(
            title = "View",
            description = "Rows shows one shelf per catalog. Grid merges everything on the page into one wall of titles.",
            isTablet = isTablet,
        ) {
            Chip(label = "Rows", selected = layout.view == PageView.Rows, onClick = { PagesRepository.setPageView(pageId, PageView.Rows) })
            Chip(label = "Grid", selected = layout.view == PageView.Grid, onClick = { PagesRepository.setPageView(pageId, PageView.Grid) })
        }
    }
}

// ── Rows ──────────────────────────────────────────────────────────────────────────────────────────────────────────

@Composable
private fun RowsEditor(isTablet: Boolean, pageId: String, rows: List<PageRow>) {
    val tokens = MaterialTheme.nuvio
    val hapticFeedback = LocalHapticFeedback.current
    val keys = rows.map { it.key }
    val shown = rows.count { !it.hidden }
    var renaming by remember(pageId) { mutableStateOf<String?>(null) }
    val lazyListState = rememberLazyListState()
    val reorderState = rememberReorderableLazyListState(lazyListState = lazyListState) { from, to ->
        val fromRow = rows.getOrNull(from.index) ?: return@rememberReorderableLazyListState
        val toRow = rows.getOrNull(to.index) ?: return@rememberReorderableLazyListState
        if (fromRow.locked || toRow.locked) return@rememberReorderableLazyListState
        PagesRepository.moveRow(pageId, keys, from.index, to.index)
        hapticFeedback.performHapticFeedback(HapticFeedbackType.TextHandleMove)
    }

    SettingsGroup(isTablet = isTablet) {
        if (rows.isEmpty()) {
            HintText("No rows yet. Tick some addons above to fill this page.", isTablet)
            return@SettingsGroup
        }
        Row(
            modifier = Modifier.fillMaxWidth().padding(start = 4.dp, end = if (isTablet) 12.dp else 8.dp, top = 4.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Checkbox(
                checked = shown == rows.size,
                onCheckedChange = { all -> PagesRepository.setAllRowsHidden(pageId, keys, hidden = !all) },
                colors = checkboxColors(),
            )
            Text(
                text = "SHOWN $shown OF ${rows.size}",
                modifier = Modifier.weight(1f),
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.Bold,
                color = tokens.colors.textMuted,
            )
            TextButton(onClick = { PagesRepository.sortRowsAz(pageId, keys) { key -> rows.first { it.key == key }.title } }) {
                Icon(Icons.AutoMirrored.Rounded.Sort, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(4.dp))
                Text("Sort A–Z")
            }
        }
        SettingsGroupDivider(isTablet = isTablet)
        LazyColumn(
            modifier = Modifier.fillMaxWidth().heightIn(max = if (isTablet) 900.dp else 680.dp),
            state = lazyListState,
        ) {
            itemsIndexed(rows, key = { _, row -> row.key }) { index, row ->
                ReorderableItem(reorderState, key = row.key, enabled = !row.locked) { isDragging ->
                    val elevation by animateDpAsState(if (isDragging) 4.dp else 0.dp)
                    Surface(shadowElevation = elevation, color = if (isDragging) tokens.colors.surface else androidx.compose.ui.graphics.Color.Transparent) {
                        Column {
                            if (index > 0) SettingsGroupDivider(isTablet = isTablet)
                            PageRowEditor(
                                isTablet = isTablet,
                                pageId = pageId,
                                row = row,
                                orderedKeys = keys,
                                renaming = renaming == row.key,
                                onRenamingChange = { renaming = if (it) row.key else null },
                                dragHandleScope = this@ReorderableItem,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PageRowEditor(
    isTablet: Boolean,
    pageId: String,
    row: PageRow,
    orderedKeys: List<String>,
    renaming: Boolean,
    onRenamingChange: (Boolean) -> Unit,
    dragHandleScope: ReorderableCollectionItemScope,
) {
    val tokens = MaterialTheme.nuvio
    val hapticFeedback = LocalHapticFeedback.current
    Column(Modifier.fillMaxWidth().padding(start = 4.dp, end = if (isTablet) 12.dp else 8.dp, top = 6.dp, bottom = 6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(
                enabled = !row.locked,
                modifier = with(dragHandleScope) {
                    Modifier.draggableHandle(
                        enabled = !row.locked,
                        onDragStarted = { hapticFeedback.performHapticFeedback(HapticFeedbackType.LongPress) },
                        onDragStopped = { hapticFeedback.performHapticFeedback(HapticFeedbackType.TextHandleMove) },
                    )
                },
                onClick = {},
            ) {
                Icon(
                    Icons.Rounded.DragIndicator,
                    contentDescription = "Drag to reorder",
                    tint = tokens.colors.textMuted.copy(alpha = if (row.locked) 0.3f else 1f),
                )
            }
            Checkbox(
                checked = !row.hidden,
                onCheckedChange = { PagesRepository.setRowHidden(pageId, row.key, hidden = !it) },
                colors = checkboxColors(),
            )
            Column(Modifier.weight(1f).padding(horizontal = 4.dp)) {
                Text(
                    text = row.title,
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = if (row.hidden) tokens.colors.textMuted else tokens.colors.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = row.definition.addonName + if (row.title != row.defaultTitle) " · ${row.defaultTitle}" else "",
                    style = MaterialTheme.typography.bodySmall,
                    color = tokens.colors.textMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            NuvioDropdownChip(
                title = "Cards for ${row.title}",
                label = row.shape.label(),
                selectedKey = row.shape.name,
                options = RowShape.entries.map { NuvioDropdownOption(it.name, it.label()) },
                onSelected = { option -> PagesRepository.setRowShape(pageId, row.key, RowShape.valueOf(option.key)) },
            )
            SmallIcon(
                if (row.locked) Icons.Rounded.Lock else Icons.Rounded.LockOpen,
                if (row.locked) "Unlock position" else "Lock position",
                tint = if (row.locked) tokens.colors.accent else null,
            ) { PagesRepository.setRowLocked(pageId, orderedKeys, row.key, !row.locked) }
            SmallIcon(if (renaming) Icons.Rounded.Check else Icons.Rounded.Edit, if (renaming) "Done" else "Rename") { onRenamingChange(!renaming) }
            SmallIcon(Icons.Rounded.RestartAlt, "Reset row") { PagesRepository.resetRow(pageId, row.key) }
        }
        if (renaming) {
            OutlinedTextField(
                value = if (row.title == row.defaultTitle) "" else row.title,
                onValueChange = { PagesRepository.setRowTitle(pageId, row.key, it) },
                modifier = Modifier.fillMaxWidth().padding(start = 52.dp, end = 8.dp, top = 4.dp, bottom = 6.dp),
                singleLine = true,
                label = { Text("Row name") },
                placeholder = { Text(row.defaultTitle) },
                colors = fieldColors(),
            )
        }
    }
}

// ── Bits ──────────────────────────────────────────────────────────────────────────────────────────────────────────

private fun RowShape.label(): String = when (this) {
    RowShape.Auto -> "Auto"
    RowShape.Poster -> "Poster"
    RowShape.Card -> "Card"
}

private fun catalogSummary(addon: ManagedAddon): String {
    val catalogs = addon.manifest?.catalogs.orEmpty().filter { c -> c.extra.none { it.isRequired } }
    if (catalogs.isEmpty()) return "No catalogs"
    val types = catalogs.map { localizedMediaTypeLabel(it.type) }.distinct().joinToString(", ")
    return "${catalogs.size} catalog${if (catalogs.size == 1) "" else "s"} · $types"
}

@Composable
private fun CheckRow(isTablet: Boolean, title: String, subtitle: String, checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    val tokens = MaterialTheme.nuvio
    Row(
        modifier = Modifier.fillMaxWidth().padding(start = if (isTablet) 8.dp else 4.dp, end = 16.dp, top = 4.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Checkbox(checked = checked, onCheckedChange = onCheckedChange, colors = checkboxColors())
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold, color = tokens.colors.textPrimary)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = tokens.colors.textMuted)
        }
    }
}

@Composable
private fun HintText(text: String, isTablet: Boolean) {
    Text(
        text = text,
        modifier = Modifier.padding(horizontal = if (isTablet) 20.dp else 16.dp, vertical = 12.dp),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.nuvio.colors.textMuted,
    )
}

@Composable
private fun SmallIcon(
    icon: ImageVector,
    description: String,
    enabled: Boolean = true,
    tint: androidx.compose.ui.graphics.Color? = null,
    onClick: () -> Unit,
) {
    val tokens = MaterialTheme.nuvio
    IconButton(onClick = onClick, enabled = enabled) {
        Icon(
            icon,
            contentDescription = description,
            modifier = Modifier.size(20.dp),
            tint = tint ?: tokens.colors.textMuted.copy(alpha = if (enabled) 1f else 0.3f),
        )
    }
}

@Composable
private fun checkboxColors() = CheckboxDefaults.colors(
    checkedColor = MaterialTheme.nuvio.colors.accent,
    checkmarkColor = MaterialTheme.nuvio.colors.onAccent,
    uncheckedColor = MaterialTheme.nuvio.colors.textMuted,
)

@Composable
private fun fieldColors() = OutlinedTextFieldDefaults.colors(
    focusedBorderColor = MaterialTheme.nuvio.colors.borderFocus,
    unfocusedBorderColor = MaterialTheme.nuvio.colors.borderDefault,
    focusedContainerColor = MaterialTheme.nuvio.colors.surface,
    unfocusedContainerColor = MaterialTheme.nuvio.colors.surface,
)
