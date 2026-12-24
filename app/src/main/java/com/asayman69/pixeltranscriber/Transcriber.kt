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
    BENGALI("Bengali", "bn"),
}

/**
 * On-device transcription with sherpa-onnx (Whisper) via JNI.
 *
 * The WAV produced by [AudioExtractor] is split by [AudioSegmenter] into
 * speech-bearing windows of at most 30 seconds (the model's native length)
 * and each window is transcribed separately, so arbitrarily long files do
 * not blow up memory and long silences never reach the model. Must be
 * called from a background thread.
 */
class Transcriber(
    context: Context,
    private val spec: ModelSpec.Model,
) {
    private val modelManager = ModelManager(context.applicationContext, spec)

    /**
     * @param verifyIntegrity set to false when the caller already verified
     *   the files (the UI does one SHA-256 pass and shows progress).
     */
    fun transcribeWav(
        wavFile: File,
        language: TranscriptionLanguage,
        verifyIntegrity: Boolean = true,
        onProgress: (segmentIndex: Int, segmentCount: Int) -> Unit = { _, _ -> },
    ): String {
        check(modelManager.isInstalled()) {
            "Speech model is not downloaded yet. Download it first, then transcribe."
        }
        if (verifyIntegrity) {
            check(modelManager.verifyIntegrity()) {
                "The speech model files are incomplete or corrupted " +
                    "(SHA-256 mismatch). Delete the model and download it again."
            }
        }

        val dir = modelManager.modelDir
        // The catalog stores encoder/decoder/tokens under the selected model's
        // directory; pick them by role instead of hard-coding a model name.
        val encoder = spec.files.first {
            it.fileName.contains("encoder", ignoreCase = true)
        }.fileName
        val decoder = spec.files.first {
            it.fileName.contains("decoder", ignoreCase = true)
        }.fileName
        val tokens = spec.files.first {
            it.fileName.endsWith(".txt", ignoreCase = true)
        }.fileName

        val config = OfflineRecognizerConfig(
            featConfig = FeatureConfig(sampleRate = AudioSegmenter.SAMPLE_RATE, featureDim = 80),
            modelConfig = OfflineModelConfig(
                whisper = OfflineWhisperModelConfig(
                    encoder = File(dir, encoder).absolutePath,
                    decoder = File(dir, decoder).absolutePath,
                    language = language.whisperCode,
                    task = "transcribe",
                ),
                tokens = File(dir, tokens).absolutePath,
                numThreads = 4,
                debug = false,
                provider = "cpu",
            ),
            // sherpa-onnx's Whisper implementation only supports
            // greedy_search; any other value logs an error and exits the
            // process. Beam search / temperature / condition-on-previous-
            // logs are not available for Whisper in sherpa-onnx, so the
            // decoding is intentionally left at the only supported value.
            decodingMethod = "greedy_search",
        )

        val totalSamples =
            ((wavFile.length() - AudioSegmenter.WAV_HEADER_BYTES).coerceAtLeast(0) / 2)
                .toInt()
        require(totalSamples > 0) { "The extracted audio is empty." }

        val recognizer = OfflineRecognizer(null, config)
        try {
            // Pass 1: measure frame energy so silence/noise never reaches
            // the model. Pass 2 (below) decodes only the speech ranges.
            val frameRms = AudioSegmenter.computeFrameRms(wavFile, totalSamples)
            val hasSpeech = frameRms.any { it >= AudioSegmenter.SPEECH_RMS }
            val ranges = if (hasSpeech) {
                AudioSegmenter.segments(frameRms, totalSamples)
                    .ifEmpty { AudioSegmenter.fallbackWindows(totalSamples) }
            } else {
                // Digital/very low-level silence: nothing to transcribe.
                emptyList()
            }
            if (ranges.isEmpty()) return ""

            val buffer = ByteArray(AudioSegmenter.MAX_CHUNK_SECONDS *
                AudioSegmenter.SAMPLE_RATE * 2)
            val results = mutableListOf<String>()

            RandomAccessFile(wavFile, "r").use { raf ->
                for ((index, range) in ranges.withIndex()) {
                    onProgress(index + 1, ranges.size)
                    raf.seek(range.first * 2L)
                    val toRead = (range.last - range.first) * 2
                    var readBytes = 0
                    while (readBytes < toRead) {
                        val n = raf.read(buffer, readBytes, toRead - readBytes)
                        if (n < 0) break
                        readBytes += n
                    }
                    if (readBytes == 0) break

                    val shorts = ShortArray(readBytes / 2)
                    ByteBuffer.wrap(buffer, 0, readBytes)
                        .order(ByteOrder.LITTLE_ENDIAN)
                        .asShortBuffer().get(shorts)
                    val floats = FloatArray(shorts.size) {
                        shorts[it] / 32768f
                    }

                    val stream = recognizer.createStream()
                    try {
                        stream.acceptWaveform(floats, AudioSegmenter.SAMPLE_RATE)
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