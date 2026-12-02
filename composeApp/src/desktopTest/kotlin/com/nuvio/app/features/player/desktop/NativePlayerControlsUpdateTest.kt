package com.nuvio.app.features.player.desktop

import com.nuvio.app.features.player.PlayerControlsState
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlin.test.Test
import kotlin.test.assertEquals

private val unusedNativeCreate: NativePlayerCreate = { _, _, _, _, _, _, _, _, _, _ ->
    error("native create must not run in controls update unit tests")
}

class NativePlayerControlsUpdateTest {
    @Test
    fun skipsDuplicateUpdatesWhenOnlyPositionChanges() {
        val sentPayloads = mutableListOf<String>()
        val controller = NativePlayerController(
            host = NativePlayerHost(),
            nativeCreate = unusedNativeCreate,
            nativeDispose = {},
            nativeUpdateControls = { _, payload -> sentPayloads += payload },
            nativePositionMs = { 12_000L },
            nativeBufferedPositionMs = { 42_000L },
        )
        controller.setNativeHandleForTest(42L)

        val base = PlayerControlsState(title = "Episode 1", durationMs = 1_440_000L, positionMs = 0L, bufferedPositionMs = 0L)
        controller.updateControls(base)
        controller.updateControls(base.copy(positionMs = 15_000L, bufferedPositionMs = 55_000L))

        assertEquals(1, sentPayloads.size)
    }

    @Test
    fun samplesLiveNativePositionAndBufferedPositionWhenSending() {
        val sentPayloads = mutableListOf<String>()
        val controller = NativePlayerController(
            host = NativePlayerHost(),
            nativeCreate = unusedNativeCreate,
            nativeDispose = {},
            nativeUpdateControls = { _, payload -> sentPayloads += payload },
            nativePositionMs = { 123_456L },
            nativeBufferedPositionMs = { 234_567L },
        )
        controller.setNativeHandleForTest(42L)

        controller.updateControls(
            PlayerControlsState(
                title = "Episode 1",
                durationMs = 1_440_000L,
                positionMs = 0L,
                bufferedPositionMs = 0L,
            ),
        )

        assertEquals(1, sentPayloads.size)
        val payload = Json.parseToJsonElement(sentPayloads.single()).jsonObject
        assertEquals(123_456L, payload["positionMs"]?.jsonPrimitive?.long)
        assertEquals(234_567L, payload["bufferedPositionMs"]?.jsonPrimitive?.long)
    }

    @Test
    fun replayedControlsSampleFreshNativePosition() {
        val sentPayloads = mutableListOf<String>()
        var currentPositionMs = 10_000L
        var currentBufferedMs = 30_000L
        val controller = NativePlayerController(
            host = NativePlayerHost(),
            nativeCreate = unusedNativeCreate,
            nativeDispose = {},
            nativeUpdateControls = { _, payload -> sentPayloads += payload },
            nativePositionMs = { currentPositionMs },
            nativeBufferedPositionMs = { currentBufferedMs },
        )
        controller.setNativeHandleForTest(42L)

        controller.updateControls(PlayerControlsState(title = "Episode 1", durationMs = 1_440_000L))
        currentPositionMs = 95_000L
        currentBufferedMs = 150_000L

        controller.onDesktopFullscreenChanged()

        assertEquals(2, sentPayloads.size)
        val first = Json.parseToJsonElement(sentPayloads[0]).jsonObject
        val replay = Json.parseToJsonElement(sentPayloads[1]).jsonObject
        assertEquals(10_000L, first["positionMs"]?.jsonPrimitive?.long)
        assertEquals(30_000L, first["bufferedPositionMs"]?.jsonPrimitive?.long)
        assertEquals(95_000L, replay["positionMs"]?.jsonPrimitive?.long)
        assertEquals(150_000L, replay["bufferedPositionMs"]?.jsonPrimitive?.long)
    }

    @Test
    fun clampsNegativeNativeBufferedPositionToZero() {
        val sentPayloads = mutableListOf<String>()
        val controller = NativePlayerController(
            host = NativePlayerHost(),
            nativeCreate = unusedNativeCreate,
            nativeDispose = {},
            nativeUpdateControls = { _, payload -> sentPayloads += payload },
            nativePositionMs = { 5_000L },
            nativeBufferedPositionMs = { -1L },
        )
        controller.setNativeHandleForTest(42L)

        controller.updateControls(PlayerControlsState(title = "Episode 1", durationMs = 1_440_000L))

        assertEquals(1, sentPayloads.size)
        val payload = Json.parseToJsonElement(sentPayloads.single()).jsonObject
        assertEquals(5_000L, payload["positionMs"]?.jsonPrimitive?.long)
        assertEquals(0L, payload["bufferedPositionMs"]?.jsonPrimitive?.long)
    }

    @Test
    fun fallsBackToStatePositionWhenNativeQueryThrows() {
        val sentPayloads = mutableListOf<String>()
        val controller = NativePlayerController(
            host = NativePlayerHost(),
            nativeCreate = unusedNativeCreate,
            nativeDispose = {},
            nativeUpdateControls = { _, payload -> sentPayloads += payload },
            nativePositionMs = { throw UnsatisfiedLinkError("native library unavailable") },
            nativeBufferedPositionMs = { throw IllegalStateException("native bridge unavailable") },
        )
        controller.setNativeHandleForTest(42L)

        controller.updateControls(
            PlayerControlsState(
                title = "Fallback",
                durationMs = 1_440_000L,
                positionMs = 7_000L,
                bufferedPositionMs = 14_000L,
            ),
        )

        assertEquals(1, sentPayloads.size)
        val payload = Json.parseToJsonElement(sentPayloads.single()).jsonObject
        assertEquals(7_000L, payload["positionMs"]?.jsonPrimitive?.long)
        assertEquals(14_000L, payload["bufferedPositionMs"]?.jsonPrimitive?.long)
    }

    @Test
    fun skipsNativePositionQueryWhileReleasing() {
        val sentPayloads = mutableListOf<String>()
        var queriedPosition = false
        var queriedBuffered = false
        val controller = NativePlayerController(
            host = NativePlayerHost(),
            nativeCreate = unusedNativeCreate,
            nativeDispose = {},
            nativeUpdateControls = { _, payload -> sentPayloads += payload },
            nativePositionMs = {
                queriedPosition = true
                99_000L
            },
            nativeBufferedPositionMs = {
                queriedBuffered = true
                199_000L
            },
        )
        controller.setNativeHandleForTest(42L)
        controller.setReleaseRequestedForTest(true)

        controller.updateControls(
            PlayerControlsState(
                title = "Releasing",
                durationMs = 1_440_000L,
                positionMs = 3_000L,
                bufferedPositionMs = 6_000L,
            ),
        )

        assertEquals(false, queriedPosition)
        assertEquals(false, queriedBuffered)
        assertEquals(1, sentPayloads.size)
        val payload = Json.parseToJsonElement(sentPayloads.single()).jsonObject
        assertEquals(3_000L, payload["positionMs"]?.jsonPrimitive?.long)
        assertEquals(6_000L, payload["bufferedPositionMs"]?.jsonPrimitive?.long)
    }
}

private fun NativePlayerController.setNativeHandleForTest(value: Long) {
    javaClass.getDeclaredField("handle").also { field ->
        field.isAccessible = true
        field.setLong(this, value)
    }
}

private fun NativePlayerController.setReleaseRequestedForTest(value: Boolean) {
    javaClass.getDeclaredField("releaseRequested").also { field ->
        field.isAccessible = true
        field.setBoolean(this, value)
    }
}
