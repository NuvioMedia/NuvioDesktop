package com.nuvio.app.controller.audio

import java.lang.reflect.Proxy
import javax.sound.sampled.Clip
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest

@OptIn(ExperimentalCoroutinesApi::class)
class ControllerSoundClipsTest {
    private val events = mutableListOf<String>()

    private fun TestScope.clips() = ControllerSoundClips(backgroundScope, idleCloseMs = 1_000L) { sound ->
        events += "open $sound"
        fakeClip(sound)
    }

    @Test
    fun opensNothingUntilTheFirstSound() = runTest {
        val clips = clips()
        runCurrent()
        assertEquals(emptyList(), events)

        clips.play(ControllerSound.Select)
        runCurrent()
        assertEquals(listOf("open Select", "start Select"), events)
    }

    @Test
    fun reusesTheClipAndClosesItOnceIdle() = runTest {
        val clips = clips()
        clips.play(ControllerSound.Navigate)
        advanceTimeBy(900)
        clips.play(ControllerSound.Navigate)
        advanceTimeBy(900)
        assertEquals(listOf("open Navigate", "start Navigate", "start Navigate"), events)

        advanceTimeBy(200)
        assertEquals("close Navigate", events.last())

        clips.play(ControllerSound.Navigate)
        runCurrent()
        assertEquals(listOf("open Navigate", "start Navigate"), events.takeLast(2))
    }

    @Test
    fun closeReleasesEveryOpenClip() = runTest {
        val clips = clips()
        clips.play(ControllerSound.Navigate)
        clips.play(ControllerSound.Back)
        clips.close()
        runCurrent()
        assertEquals(listOf("close Navigate", "close Back"), events.takeLast(2))

        advanceTimeBy(5_000)
        assertEquals(2, events.count { it.startsWith("close") })
    }

    @Test
    fun aClipThatFailsToOpenIsRetriedOnlyAfterGoingIdle() = runTest {
        val clips = ControllerSoundClips(backgroundScope, idleCloseMs = 1_000L) { sound ->
            events += "open $sound"
            null
        }
        repeat(3) { clips.play(ControllerSound.Navigate) }
        runCurrent()
        assertEquals(listOf("open Navigate"), events)

        advanceTimeBy(1_100)
        clips.play(ControllerSound.Navigate)
        runCurrent()
        assertEquals(listOf("open Navigate", "open Navigate"), events)
    }

    private fun fakeClip(sound: ControllerSound): Clip =
        Proxy.newProxyInstance(Clip::class.java.classLoader, arrayOf(Clip::class.java)) { _, method, _ ->
            when (method.name) {
                "start", "close" -> {
                    events += "${method.name} $sound"
                    null
                }
                "isRunning" -> false
                else -> null
            }
        } as Clip
}
