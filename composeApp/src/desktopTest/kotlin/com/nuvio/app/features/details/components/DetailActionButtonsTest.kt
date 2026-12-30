package com.nuvio.app.features.details.components

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performMouseInput
import com.nuvio.app.controller.LocalIsControllerNavigationActive
import com.nuvio.app.core.ui.NuvioTheme
import org.junit.Rule
import kotlin.test.Test
import kotlin.test.assertEquals

class DetailActionButtonsTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun controllerNavigationDismissesVisibleTooltips() {
        var navigating by mutableStateOf(false)
        compose.setContent {
            NuvioTheme {
                CompositionLocalProvider(LocalIsControllerNavigationActive provides navigating) {
                    DetailActionButtons(
                        actionsMenuLabel = "More actions",
                        secondaryActions = listOf(DetailSecondaryAction("Watched", Icons.Default.CheckCircle, onClick = {})),
                    )
                }
            }
        }
        compose.onNodeWithContentDescription("More actions").performMouseInput { enter(center) }
        compose.mainClock.advanceTimeBy(600)
        compose.onNodeWithText("More actions").assertIsDisplayed()
        compose.runOnIdle { navigating = true }
        compose.mainClock.advanceTimeBy(300)
        compose.onNodeWithText("More actions").assertDoesNotExist()
    }

    @Test
    fun hoverNamesActionsWithoutTriggeringThemAndClicksStillWork() {
        var clicks = 0
        compose.setContent {
            NuvioTheme {
                DetailActionButtons(
                    actionsMenuLabel = "More actions",
                    secondaryActions = listOf(
                        DetailSecondaryAction("Mark watched", Icons.Default.CheckCircle, onClick = { clicks++ }),
                    ),
                )
            }
        }
        for (label in listOf("More actions", "Mark watched")) {
            val button = compose.onNodeWithContentDescription(label)
            button.assertIsDisplayed()
            button.performMouseInput { enter(center) }
            compose.mainClock.advanceTimeBy(600)
            compose.onNodeWithText(label).assertIsDisplayed()
            assertEquals(0, clicks)
            button.performMouseInput { click() }
            compose.mainClock.advanceTimeBy(300)
            button.performMouseInput { exit() }
            compose.onNodeWithText(label).assertDoesNotExist()
        }
        assertEquals(1, clicks)
    }
}
