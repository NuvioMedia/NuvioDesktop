package com.nuvio.app.core.ui

import com.nuvio.app.controller.ControllerEvent
import com.nuvio.app.controller.ControllerManager
import com.nuvio.app.controller.XboxButton
import java.awt.Canvas
import java.awt.Cursor
import java.awt.Panel
import java.awt.Point
import java.awt.event.MouseEvent
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertTrue

class NavigationCursorTest {
    @AfterTest
    fun resetController() {
        ControllerManager.forceDeactivateController()
        ControllerManager.updateConnectedCount(0)
    }

    @Test
    fun restoresTheOriginalTargetsWhenFocusChanges() {
        val window = Panel()
        val content = Canvas()
        window.add(content)
        content.cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
        val hidden = Cursor.getPredefinedCursor(Cursor.CROSSHAIR_CURSOR)
        val restore = hideNavigationCursor(listOf(window, content), hidden)

        assertSame(hidden, content.cursor)
        window.remove(content)
        restore()

        assertFalse(content.isCursorSet)
        assertFalse(window.isCursorSet)
        assertSame(Cursor.getDefaultCursor(), content.cursor)
    }

    @Test
    fun leavesCursorsSetByOtherComponentsAlone() {
        val input = Canvas()
        val text = Cursor.getPredefinedCursor(Cursor.TEXT_CURSOR)
        val hidden = Cursor.getPredefinedCursor(Cursor.CROSSHAIR_CURSOR)
        input.cursor = text
        val restore = hideNavigationCursor(listOf(input), hidden)
        restore()
        assertSame(text, input.cursor)

        val restoreAgain = hideNavigationCursor(listOf(input), hidden)
        input.cursor = Cursor.getDefaultCursor()
        restoreAgain()
        assertSame(Cursor.getDefaultCursor(), input.cursor)
    }

    @Test
    fun acceptsMouseInputImmediatelyAndIgnoresLayoutEventsAtTheSamePosition() {
        val origin = Point(20, 40)
        fun event(id: Int, x: Int = 20) = MouseEvent(Canvas(), id, 0L, 0, 0, 0, x, 40, 0, false, 0)

        assertFalse(event(MouseEvent.MOUSE_EXITED).isPointerInput(origin))
        assertFalse(event(MouseEvent.MOUSE_MOVED).isPointerInput(origin))
        assertTrue(event(MouseEvent.MOUSE_MOVED, 21).isPointerInput(origin))
        assertTrue(event(MouseEvent.MOUSE_PRESSED).isPointerInput(origin))
        assertTrue(event(MouseEvent.MOUSE_WHEEL).isPointerInput(origin))
        assertTrue(event(MouseEvent.MOUSE_DRAGGED).isPointerInput(origin))
    }

    @Test
    fun lastPadDisconnectEndsControllerNavigationButLeavesKeyboardNavigationAlone() {
        ControllerManager.updateConnectedCount(2)
        ControllerManager.notifyControllerInput()
        ControllerManager.updateConnectedCount(1)
        assertTrue(ControllerManager.isNavigationActive.value)
        ControllerManager.updateConnectedCount(0)
        assertFalse(ControllerManager.isNavigationActive.value)
        assertFalse(ControllerManager.isControllerActive.value)

        ControllerManager.updateConnectedCount(1)
        ControllerManager.notifyNavigationInput()
        ControllerManager.updateConnectedCount(0)
        assertTrue(ControllerManager.isNavigationActive.value)
    }

    @Test
    fun controllerReleaseEventsDoNotHideThePointerAgain() {
        ControllerManager.notifyControllerInput()
        ControllerManager.forceDeactivateController()
        ControllerManager.dispatchEvent(ControllerEvent.ButtonReleased(XboxButton.A))
        ControllerManager.dispatchEvent(ControllerEvent.AnalogScroll(0f, 0f))
        assertFalse(ControllerManager.isNavigationActive.value)
    }
}
