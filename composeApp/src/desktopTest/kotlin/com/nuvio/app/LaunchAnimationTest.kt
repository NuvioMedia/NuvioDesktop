package com.nuvio.app

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.nuvio.app.features.settings.AppIconOption
import org.junit.Rule
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals

class LaunchAnimationTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun visibleWindowFinishesTheIntroWithoutTakingFocus() {
        val window = object : LifecycleOwner {
            override val lifecycle = LifecycleRegistry.createUnsafe(this).apply {
                currentState = Lifecycle.State.STARTED
            }
        }
        val completions = AtomicInteger()
        compose.setContent {
            CompositionLocalProvider(
                LocalLifecycleOwner provides window,
                LocalLaunchIcon provides AppIconOption.ARCTIC_BLUE,
            ) {
                LaunchAnimation { completions.incrementAndGet() }
            }
        }
        compose.waitUntil(5_000) { completions.get() > 0 }
        compose.runOnIdle { window.lifecycle.currentState = Lifecycle.State.RESUMED }
        compose.runOnIdle { assertEquals(1, completions.get()) }
    }
}
