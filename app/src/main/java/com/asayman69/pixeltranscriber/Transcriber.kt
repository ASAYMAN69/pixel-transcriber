package com.asayman69.pixeltranscriber

import android.content.Context
import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.OfflineModelConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
import com.k2fsa.sherpa.onnx.OfflineWhisperModelConfig
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Language choice exposed in the UI. Maps to sherpa-onnx Whisper config:
 * an empty language makes Whisper auto-detect (see sherpa-onnx
 * offline-whisper-model-config: "If it is not given for a multilingual
 * model, we will infer the language from the input audio file").
 */
enum class TranscriptionLanguage(val displayName: String, val whisperCode: String) {
    AUTO("Auto-detect", ""),
    ENGLISH("English", "en"),
    HINDI("Hindi", "hi"),
}

/**
 * On-device transcription with sherpa-onnx (Whisper) via JNI.
 * The WAV produced by [AudioExtractor] is read in 25-second segments and
 * each segment is transcribed separately, so arbitrarily long files do not
 * blow up memory. Must be called from a background thread.
 */
class Transcriber(context: Context) {
    private val modelManager = ModelManager(context.applicationContext)

    fun transcribeWav(
        wavFile: File,
        language: TranscriptionLanguage,
        onProgress: (segmentIndex: Int, segmentCount: Int) -> Unit = { _, _ -> },
    ): String {
        check(modelManager.isInstalled()) {
            "Speech model is not downloaded yet. Download it first, then transcribe."
        }
        val dir = modelManager.modelDir
        val encoder = File(dir, "base-encoder.int8.onnx").absolutePath
        val decoder = File(dir, "base-decoder.int8.onnx").absolutePath
        val tokens = File(dir, "base-tokens.txt").absolutePath

        val config = OfflineRecognizerConfig(
            featConfig = FeatureConfig(sampleRate = 16_000, featureDim = 80),
            modelConfig = OfflineModelConfig(
                whisper = OfflineWhisperModelConfig(
                    encoder = encoder,
                    decoder = decoder,
                    language = language.whisperCode,
                    task = "transcribe",
                ),
                tokens = tokens,
                numThreads = 4,
                debug = false,
                provider = "cpu",
            ),
            decodingMethod = "greedy_search",
        )

        val recognizer = OfflineRecognizer(null, config)
        try {
            val totalSamples = ((wavFile.length() - 44).coerceAtLeast(0)) / 2
            require(totalSamples > 0) { "The extracted audio is empty." }
            val segmentSamples = 25 * 16_000
            val segmentCount =
                ((totalSamples + segmentSamples - 1) / segmentSamples).toInt()
            val results = mutableListOf<String>()

            RandomAccessFile(wavFile, "r").use { raf ->
                raf.seek(44) // header written by WavWriter
                val buffer = ByteArray(segmentSamples * 2)
                for (segment in 0 until segmentCount) {
                    onProgress(segment + 1, segmentCount)
                    val toReadSamples = minOf(
                        segmentSamples.toLong(),
                        totalSamples - segment * segmentSamples.toLong()
                    ).toInt()
                    var readBytes = 0
                    while (readBytes < toReadSamples * 2) {
                        val n = raf.read(
                            buffer, readBytes, toReadSamples * 2 - readBytes
                        )
                        if (n < 0) break
                        readBytes += n
                    }
                    val shorts = ShortArray(readBytes / 2)
                    ByteBuffer.wrap(buffer, 0, readBytes)
                        .order(ByteOrder.LITTLE_ENDIAN)
                        .asShortBuffer().get(shorts)
                    val floats = FloatArray(shorts.size) { shorts[it] / 32768f }

                    val stream = recognizer.createStream()
                    try {
                        stream.acceptWaveform(floats, 16_000)
                        recognizer.decode(stream)
                        val text = recognizer.getResult(stream).text.trim()
                        if (text.isNotEmpty()) results.add(text)
                    } finally {
                        stream.release()
                    }
                }
            }
            return results.joinToString(" ").trim()
        } finally {
            recognizer.release()
        }
    }
}
