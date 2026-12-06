package com.nuvio.app.core.ui

import java.awt.event.KeyEvent
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PlatformKeyboardNavigationTextFieldTest {
    @Test
    fun leftAndRightBypassNavigationWhenSingleLineTextFieldIsFocused() {
        assertTrue(
            shouldBypassArrowNavigation(
                keyCode = KeyEvent.VK_LEFT,
                hasModifier = false,
                isEditableTextFocused = true,
                isMultilineEditableText = false,
            ),
        )
        assertTrue(
            shouldBypassArrowNavigation(
                keyCode = KeyEvent.VK_RIGHT,
                hasModifier = false,
                isEditableTextFocused = true,
                isMultilineEditableText = false,
            ),
        )
    }

    @Test
    fun upAndDownStillNavigateOutOfSingleLineTextField() {
        assertFalse(
            shouldBypassArrowNavigation(
                keyCode = KeyEvent.VK_UP,
                hasModifier = false,
                isEditableTextFocused = true,
                isMultilineEditableText = false,
            ),
        )
        assertFalse(
            shouldBypassArrowNavigation(
                keyCode = KeyEvent.VK_DOWN,
                hasModifier = false,
                isEditableTextFocused = true,
                isMultilineEditableText = false,
            ),
        )
    }

    @Test
    fun upAndDownBypassNavigationInsideMultilineTextField() {
        assertTrue(
            shouldBypassArrowNavigation(
                keyCode = KeyEvent.VK_UP,
                hasModifier = false,
                isEditableTextFocused = true,
                isMultilineEditableText = true,
            ),
        )
        assertTrue(
            shouldBypassArrowNavigation(
                keyCode = KeyEvent.VK_DOWN,
                hasModifier = false,
                isEditableTextFocused = true,
                isMultilineEditableText = true,
            ),
        )
    }

    @Test
    fun modifiedArrowKeysAlwaysBypassGlobalNavigation() {
        assertTrue(
            shouldBypassArrowNavigation(
                keyCode = KeyEvent.VK_LEFT,
                hasModifier = true,
                isEditableTextFocused = false,
            ),
        )
        assertTrue(
            shouldBypassArrowNavigation(
                keyCode = KeyEvent.VK_RIGHT,
                hasModifier = true,
                isEditableTextFocused = true,
            ),
        )
        assertTrue(
            shouldBypassArrowNavigation(
                keyCode = KeyEvent.VK_DOWN,
                hasModifier = true,
                isEditableTextFocused = true,
                isMultilineEditableText = false,
            ),
        )
    }

    @Test
    fun unmodifiedArrowKeysKeepNavigatingWhenNoTextFieldIsFocused() {
        assertFalse(
            shouldBypassArrowNavigation(
                keyCode = KeyEvent.VK_LEFT,
                hasModifier = false,
                isEditableTextFocused = false,
            ),
        )
        assertFalse(
            shouldBypassArrowNavigation(
                keyCode = KeyEvent.VK_RIGHT,
                hasModifier = false,
                isEditableTextFocused = false,
            ),
        )
        assertFalse(
            shouldBypassArrowNavigation(
                keyCode = KeyEvent.VK_UP,
                hasModifier = false,
                isEditableTextFocused = false,
            ),
        )
        assertFalse(
            shouldBypassArrowNavigation(
                keyCode = KeyEvent.VK_DOWN,
                hasModifier = false,
                isEditableTextFocused = false,
            ),
        )
    }
}
