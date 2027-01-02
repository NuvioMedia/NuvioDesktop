package com.nuvio.app.features.player.desktop

import com.nuvio.app.features.player.PlayerControlsState
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlin.test.Test
import kotlin.test.assertEquals

private val unusedNativeCreate: NativePlayerCreate = { _, _, _, _, _, _, _, _, _, _, _, _ ->
    error("native create must not run in controls update unit tests")
}

class NativePlayerControlsUpdateTest {
    private val sentPayloads = mutableListOf<String>()
    private val controller = NativePlayerController(
        host = NativePlayerHost(),
        nativeCreate = unusedNativeCreate,
        nativeDispose = {},
        nativeUpdateControls = { _, payload -> sentPayloads += payload },
    ).also { it.setNativeHandleForTest(42L) }

    private fun sent(index: Int): JsonObject = Json.parseToJsonElement(sentPayloads[index]).jsonObject

    @Test
    fun skipsDuplicateUpdatesWhenOnlyPositionChanges() {
        controller.setPositionSampleForTest(NativePlayerPositionSample(42L, 12_000L, 42_000L))

        val base = PlayerControlsState(title = "Episode 1", durationMs = 1_440_000L, positionMs = 0L, bufferedPositionMs = 0L)
        controller.updateControls(base)
        controller.updateControls(base.copy(positionMs = 15_000L, bufferedPositionMs = 55_000L))

        assertEquals(1, sentPayloads.size)
    }

    @Test
    fun sendsLatestSnapshotPositionWithStructuralUpdate() {
        controller.setPositionSampleForTest(NativePlayerPositionSample(42L, 123_456L, 234_567L))

        controller.updateControls(PlayerControlsState(title = "Episode 1", durationMs = 1_440_000L))

        assertEquals(1, sentPayloads.size)
        assertEquals(123_456L, sent(0)["positionMs"]?.jsonPrimitive?.long)
        assertEquals(234_567L, sent(0)["bufferedPositionMs"]?.jsonPrimitive?.long)
    }

    @Test
    fun replayedControlsSendTheNewerSnapshotPosition() {
        controller.setPositionSampleForTest(NativePlayerPositionSample(42L, 10_000L, 30_000L))
        controller.updateControls(PlayerControlsState(title = "Episode 1", durationMs = 1_440_000L))
        controller.setPositionSampleForTest(NativePlayerPositionSample(42L, 95_000L, 150_000L))

        controller.onDesktopFullscreenChanged()

        assertEquals(2, sentPayloads.size)
        assertEquals(10_000L, sent(0)["positionMs"]?.jsonPrimitive?.long)
        assertEquals(30_000L, sent(0)["bufferedPositionMs"]?.jsonPrimitive?.long)
        assertEquals(95_000L, sent(1)["positionMs"]?.jsonPrimitive?.long)
        assertEquals(150_000L, sent(1)["bufferedPositionMs"]?.jsonPrimitive?.long)
    }

    @Test
    fun clampsNegativeBufferedPositionToZero() {
        controller.setPositionSampleForTest(NativePlayerPositionSample(42L, 5_000L, -1L))

        controller.updateControls(PlayerControlsState(title = "Episode 1", durationMs = 1_440_000L))

        assertEquals(5_000L, sent(0)["positionMs"]?.jsonPrimitive?.long)
        assertEquals(0L, sent(0)["bufferedPositionMs"]?.jsonPrimitive?.long)
    }

    @Test
    fun keepsStatePositionBeforeTheFirstSnapshot() {
        controller.updateControls(
            PlayerControlsState(title = "Fallback", durationMs = 1_440_000L, positionMs = 7_000L, bufferedPositionMs = 14_000L),
        )

        assertEquals(7_000L, sent(0)["positionMs"]?.jsonPrimitive?.long)
        assertEquals(14_000L, sent(0)["bufferedPositionMs"]?.jsonPrimitive?.long)
    }

    @Test
    fun ignoresSnapshotPositionFromAnotherPlayerHandle() {
        controller.setPositionSampleForTest(NativePlayerPositionSample(7L, 99_000L, 199_000L))

        controller.updateControls(
            PlayerControlsState(title = "New source", durationMs = 1_440_000L, positionMs = 3_000L, bufferedPositionMs = 6_000L),
        )

        assertEquals(3_000L, sent(0)["positionMs"]?.jsonPrimitive?.long)
        assertEquals(6_000L, sent(0)["bufferedPositionMs"]?.jsonPrimitive?.long)
    }
}

private fun NativePlayerController.setNativeHandleForTest(value: Long) {
    javaClass.getDeclaredField("handle").also { field ->
        field.isAccessible = true
        field.setLong(this, value)
    }
}

private fun NativePlayerController.setPositionSampleForTest(value: NativePlayerPositionSample) {
    javaClass.getDeclaredField("lastPositionSample").also { field ->
        field.isAccessible = true
        field.set(this, value)
    }
}
