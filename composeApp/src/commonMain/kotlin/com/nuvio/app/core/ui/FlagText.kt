package com.nuvio.app.core.ui

import androidx.compose.ui.text.AnnotatedString

/** Draws flag emojis in [text] on platforms whose system fonts lack them. */
internal expect fun withFlagGlyphs(text: String): AnnotatedString
