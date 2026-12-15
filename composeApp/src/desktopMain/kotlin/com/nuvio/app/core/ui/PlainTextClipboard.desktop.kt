@file:OptIn(ExperimentalComposeUiApi::class)

package com.nuvio.app.core.ui

import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.platform.ClipEntry
import java.awt.datatransfer.DataFlavor
import java.awt.datatransfer.StringSelection
import java.awt.datatransfer.Transferable

internal actual fun plainTextClipEntry(text: String): ClipEntry =
    ClipEntry(StringSelection(text))

internal actual suspend fun ClipEntry.readPlainText(): String? =
    (nativeClipEntry as? Transferable)
        ?.takeIf { it.isDataFlavorSupported(DataFlavor.stringFlavor) }
        ?.let { runCatching { it.getTransferData(DataFlavor.stringFlavor) as? String }.getOrNull() }
