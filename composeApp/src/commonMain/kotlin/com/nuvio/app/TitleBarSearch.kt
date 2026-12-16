package com.nuvio.app

import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.focus.FocusRequester

// Window-scoped so the search page and title bar share one editable query.
internal class TitleBarSearch {
    val query = mutableStateOf("")
    val settingsQuery = mutableStateOf("")
    var openSettingsSearch by mutableStateOf<(() -> Unit)?>(null)
    val activeQuery get() = if (openSettingsSearch != null) settingsQuery else query

    fun showResults() {
        (openSettingsSearch ?: openSearch)?.invoke()
    }

    val focusRequester = FocusRequester()
    var focused by mutableStateOf(false)
    var attached by mutableStateOf(false)
    var openSearch by mutableStateOf<(() -> Unit)?>(null)
}

internal val LocalTitleBarSearch = compositionLocalOf<TitleBarSearch?> { null }
