/*
 * Ported from NuvioDeck (https://github.com/kllakm/NuvioDeck), GPLv3.
 */
package com.nuvio.app.controller.audio

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.ByteArrayInputStream
import javax.sound.sampled.AudioFormat
import javax.sound.sampled.AudioInputStream
import javax.sound.sampled.AudioSystem
import javax.sound.sampled.Clip
import javax.sound.sampled.FloatControl
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Desktop (javax.sound) implementation of the navigation sounds.
 *
 * Clips are opened on the first sound and closed again once navigation goes quiet, because an open
 * clip keeps an audio stream running even while it is silent. When the bundled WAV files are
 * unavailable (e.g. an unpackaged run), small PCM variants are synthesised.
 */
internal object DesktopControllerSound : ControllerSoundPlayer.Backend {
    private val clips = ControllerSoundClips(
        scope = CoroutineScope(Dispatchers.IO.limitedParallelism(1)),
        open = ::openClip,
    )

    @Volatile
    private var lastNavigateTime = 0L
    private const val NAVIGATE_DEBOUNCE_MS = 60L

    fun install() {
        ControllerSoundSettings.ensureLoaded()
        ControllerSoundPlayer.backend = this
    }

    fun uninstall() {
        if (ControllerSoundPlayer.backend === this) ControllerSoundPlayer.backend = null
        clips.close()
    }

    private fun openClip(sound: ControllerSound): Clip? = when (sound) {
        ControllerSound.Navigate -> loadClip("/controller/audio/navigate.wav") ?: synthesizeNavigateClip()
        ControllerSound.Select -> loadClip("/controller/audio/select.wav") ?: synthesizeSelectClip()
        ControllerSound.Back -> loadClip("/controller/audio/back.wav") ?: synthesizeBackClip()
    }

    private fun loadClip(resourcePath: String): Clip? = runCatching {
        val stream = javaClass.getResourceAsStream(resourcePath) ?: return@runCatching null
        val wav = stream.use { it.readBytes() }
        val clip = AudioSystem.getClip()
        clip.open(AudioSystem.getAudioInputStream(ByteArrayInputStream(wav)))
        tuneVolume(clip, -15.0f)
        clip
    }.getOrNull()

    private fun tuneVolume(clip: Clip, targetGainDb: Float) {
        runCatching {
            if (clip.isControlSupported(FloatControl.Type.MASTER_GAIN)) {
                val gain = clip.getControl(FloatControl.Type.MASTER_GAIN) as FloatControl
                gain.value = targetGainDb.coerceIn(gain.minimum, gain.maximum)
            }
        }
    }

    override fun playNavigate() {
        if (!ControllerSoundSettings.isEnabled()) return
        val now = System.currentTimeMillis()
        if (now - lastNavigateTime < NAVIGATE_DEBOUNCE_MS) return
        lastNavigateTime = now
        clips.play(ControllerSound.Navigate)
    }

    override fun playSelect() {
        if (!ControllerSoundSettings.isEnabled()) return
        clips.play(ControllerSound.Select)
    }

    override fun playBack() {
        if (!ControllerSoundSettings.isEnabled()) return
        clips.play(ControllerSound.Back)
    }

    // Fallback synthesizers (16-bit 44.1 kHz mono PCM), used when the WAV resources are missing.
    private fun synthesizeNavigateClip(): Clip? = runCatching {
        val sampleRate = 44100f
        val numSamples = (0.032 * sampleRate).toInt()
        val buffer = ByteArray(numSamples * 2)
        for (i in 0 until numSamples) {
            val t = i / sampleRate.toDouble()
            val click = sin(2.0 * PI * 1800.0 * t) * exp(-t / 0.005) * 0.12
            val thud = sin(2.0 * PI * 130.0 * t) * exp(-t / 0.012) * 0.14
            writeSample(buffer, i, (click + thud) * 32767.0)
        }
        createClipFromPcm(buffer, sampleRate)
    }.getOrNull()

    private fun synthesizeSelectClip(): Clip? = runCatching {
        val sampleRate = 44100f
        val numSamples = (0.090 * sampleRate).toInt()
        val buffer = ByteArray(numSamples * 2)
        var phase1 = 0.0
        var phase2 = 0.0
        for (i in 0 until numSamples) {
            val t = i / sampleRate.toDouble()
            val env = min(1.0, t / 0.006) * exp(-t / 0.035)
            val freq1 = 440.0 + (520.0 * min(1.0, t / 0.050))
            val freq2 = freq1 * 1.5
            phase1 += 2.0 * PI * freq1 / sampleRate
            phase2 += 2.0 * PI * freq2 / sampleRate
            writeSample(buffer, i, (sin(phase1) * 0.18 + sin(phase2) * 0.06) * env * 32767.0)
        }
        createClipFromPcm(buffer, sampleRate)
    }.getOrNull()

    private fun synthesizeBackClip(): Clip? = runCatching {
        val sampleRate = 44100f
        val numSamples = (0.080 * sampleRate).toInt()
        val buffer = ByteArray(numSamples * 2)
        var phase = 0.0
        for (i in 0 until numSamples) {
            val t = i / sampleRate.toDouble()
            val env = min(1.0, t / 0.005) * exp(-t / 0.028)
            val freq = 580.0 - (290.0 * min(1.0, t / 0.060))
            phase += 2.0 * PI * freq / sampleRate
            writeSample(buffer, i, sin(phase) * 0.17 * env * 32767.0)
        }
        createClipFromPcm(buffer, sampleRate)
    }.getOrNull()

    private fun writeSample(buffer: ByteArray, index: Int, value: Double) {
        val sample = value.roundToInt().coerceIn(-32767, 32767)
        buffer[index * 2] = (sample and 0xFF).toByte()
        buffer[index * 2 + 1] = ((sample shr 8) and 0xFF).toByte()
    }

    private fun createClipFromPcm(pcmData: ByteArray, sampleRate: Float): Clip {
        val format = AudioFormat(sampleRate, 16, 1, true, false)
        val audioStream = AudioInputStream(ByteArrayInputStream(pcmData), format, pcmData.size.toLong() / 2)
        val clip = AudioSystem.getClip()
        clip.open(audioStream)
        tuneVolume(clip, -15.0f)
        return clip
    }
}

internal enum class ControllerSound { Navigate, Select, Back }

/**
 * Opens each clip on first use and closes all of them after [idleCloseMs] without a sound.
 * A clip that fails to open is not tried again until then, so a missing audio device is not
 * probed on every key press.
 * [scope] must run one coroutine at a time; it is the only place that touches the clips.
 */
internal class ControllerSoundClips(
    private val scope: CoroutineScope,
    private val idleCloseMs: Long = 5_000L,
    private val open: (ControllerSound) -> Clip?,
) {
    private val clips = mutableMapOf<ControllerSound, Clip?>()
    private var idleClose: Job? = null

    fun play(sound: ControllerSound) {
        scope.launch {
            idleClose?.cancel()
            runCatching {
                if (sound !in clips) clips[sound] = open(sound)
                val clip = clips[sound] ?: return@runCatching
                if (clip.isRunning) clip.stop()
                clip.framePosition = 0
                clip.start()
            }
            idleClose = scope.launch {
                delay(idleCloseMs)
                closeClips()
            }
        }
    }

    fun close() {
        scope.launch {
            idleClose?.cancel()
            closeClips()
        }
    }

    private fun closeClips() {
        clips.values.forEach { clip -> runCatching { clip?.close() } }
        clips.clear()
    }
}
