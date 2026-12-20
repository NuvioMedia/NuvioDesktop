package com.nuvio.app.features.audiosync

import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.OfflineModelConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
import com.k2fsa.sherpa.onnx.OfflineTransducerModelConfig
import com.nuvio.app.features.audiosync.asr.AsrTokens
import com.nuvio.app.features.audiosync.asr.SpeechToText
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

private const val SPEECH_SAMPLE_RATE = 16_000

private class DesktopSpeechToText(files: DesktopAsrModel.RecognizerFiles, threads: Int) : SpeechToText {
    private val recognizer = OfflineRecognizer(
        OfflineRecognizerConfig.builder()
            .setFeatureConfig(
                FeatureConfig.builder()
                    .setSampleRate(SPEECH_SAMPLE_RATE)
                    .setFeatureDim(80)
                    .build(),
            )
            .setOfflineModelConfig(
                OfflineModelConfig.builder()
                    .setTransducer(
                        OfflineTransducerModelConfig.builder()
                            .setEncoder(files.encoder)
                            .setDecoder(files.decoder)
                            .setJoiner(files.joiner)
                            .build(),
                    )
                    .setTokens(files.tokens)
                    .setNumThreads(threads)
                    .setModelType("transducer")
                    .setProvider(files.provider)
                    .build(),
            )
            .setDecodingMethod("greedy_search")
            .build(),
    )

    override fun transcribe(samples: FloatArray): List<Pair<Double, String>> {
        if (samples.isEmpty()) return emptyList()
        val stream = recognizer.createStream()
        try {
            stream.acceptWaveform(samples, SPEECH_SAMPLE_RATE)
            recognizer.decode(stream)
            val result = recognizer.getResult(stream)
            return AsrTokens.merge(result.tokens.asList(), result.timestamps.map { it.toDouble() })
        } finally {
            stream.release()
        }
    }

    fun close() = recognizer.release()
}

internal object DesktopSharedRecognizer {
    private const val KEEP_AFTER_LAST_USE_MS = 3 * 60_000L

    private val lock = Any()
    private val closer = Executors.newSingleThreadScheduledExecutor { runnable ->
        Thread(runnable, "NuvioAsrRelease").apply { isDaemon = true }
    }
    private var recognizer: DesktopSpeechToText? = null
    private var users = 0
    private var pendingClose: ScheduledFuture<*>? = null

    fun acquire(): SpeechToText? = synchronized(lock) {
        pendingClose?.cancel(false)
        pendingClose = null
        val current = recognizer ?: run {
            val files = DesktopAsrModel.recognizerFiles() ?: return null
            val threads = (Runtime.getRuntime().availableProcessors() / 2).coerceIn(1, 4)
            DesktopSpeechToText(files, threads).also { recognizer = it }
        }
        users++
        current
    }

    fun release() = synchronized(lock) {
        if (users == 0) return
        users--
        if (users > 0) return
        pendingClose = closer.schedule({
            synchronized(lock) {
                if (users == 0) {
                    recognizer?.close()
                    recognizer = null
                }
            }
        }, KEEP_AFTER_LAST_USE_MS, TimeUnit.MILLISECONDS)
    }
}

internal object DesktopAudioSyncRecognizers : AudioSyncRecognizers {
    override fun isModelReady(): Boolean = DesktopAsrModel.isReady()

    override fun acquire(): SpeechToText? = DesktopSharedRecognizer.acquire()

    override fun release() {
        DesktopSharedRecognizer.release()
    }
}
