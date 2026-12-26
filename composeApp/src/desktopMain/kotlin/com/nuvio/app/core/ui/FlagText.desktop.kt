package com.nuvio.app.core.ui

import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.platform.Font
import com.nuvio.app.features.player.desktop.DesktopHostOs

/** Pairs of regional indicator symbols, matched by code point rather than by surrogate halves. */
private val flagPattern = Regex("[\\x{1F1E6}-\\x{1F1FF}]{2}")

/** Windows ships no flag glyphs in its emoji font and shows two letters instead. */
private val flagFontFamily: FontFamily? by lazy {
    if (DesktopHostOs.current != DesktopHostOs.WINDOWS) return@lazy null
    object {}.javaClass.getResourceAsStream("/fonts/TwemojiCountryFlags.ttf")
        ?.use { FontFamily(Font("NuvioFlags", it.readBytes())) }
}

internal actual fun withFlagGlyphs(text: String): AnnotatedString {
    val matches = flagPattern.findAll(text).toList()
    val family = if (matches.isEmpty()) null else flagFontFamily
    if (family == null) return AnnotatedString(text)
    return AnnotatedString.Builder(text).apply {
        matches.forEach { addStyle(SpanStyle(fontFamily = family), it.range.first, it.range.last + 1) }
    }.toAnnotatedString()
}
