package com.asayman69.pixeltranscriber

import android.content.Context
import android.util.Log
import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.OfflineModelConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
import com.k2fsa.sherpa.onnx.OfflineTransducerModelConfig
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
    ENGLISH("English", "en"),
}

/**
 * Resolves the Whisper language code to the UI option. The app is
 * English-only for now, so any code (including empty/auto, Hindi, Bengali)
 * falls back to English. Kept pure so the mapping can be unit-tested.
 */
fun languageFromWhisperCode(code: String): TranscriptionLanguage =
    TranscriptionLanguage.entries.firstOrNull { it.whisperCode == code }
        ?: TranscriptionLanguage.ENGLISH

// Logging helpers live in Diagnostics.kt (always on for one summary
// line per job; per-segment detail in debug builds or with
// -PbengaliDiagnostics).

/**
 * On-device transcription with sherpa-onnx (Whisper) via JNI.
 *
 * The WAV produced by [AudioExtractor] is split by [AudioSegmenter] into
 * speech-bearing windows of at most 30 seconds (the model's native length)
 * and each window is transcribed separately, so arbitrarily long files do
 * not blow up memory and long silences never reach the model.
 *
 * The recognizer is loaded lazily (only when there are speech ranges to
 * decode) and owned by a [ModelHolder]. The holder's owner releases it in a
 * finally block on finish/cancel/interruption; when this class creates the
 * holder itself it releases it too. Must be called from a background
 * thread.
 */
class Transcriber(
    context: Context,
    private val spec: ModelSpec.Model,
    externalHolder: ModelHolder<OfflineRecognizer>? = null,
) {
    private val appContext = context.applicationContext
    private val modelManager = ModelManager(appContext, spec)
    private val ownHolder = externalHolder == null
    private val holder: ModelHolder<OfflineRecognizer> =
        externalHolder ?: ModelHolder<OfflineRecognizer> { it.release() }

    /**
     * Convenience wrapper returning just the text (used by simple callers).
     * The background service uses [transcribeWavResult] to learn about a
     * cancel and keep a partial transcript.
     */
    fun transcribeWav(
        wavFile: File,
        language: TranscriptionLanguage,
        verifyIntegrity: Boolean = true,
        onProgress: (segmentIndex: Int, segmentCount: Int) -> Unit = { _, _ -> },
    ): String = transcribeWavResult(
        wavFile = wavFile,
        language = language,
        verifyIntegrity = verifyIntegrity,
        onProgress = onProgress,
    ).text

    /**
     * @param isCancelled polled between segments (and before loading the
     *   model); cancellation cannot preempt an in-progress native decode
     *   of one 30 s segment, but the loop stops promptly afterwards and
     *   the caller still gets completed segments as a partial result.
     * @param verifyIntegrity set to false when the caller already verified
     *   the files (the service does one SHA-256 pass and shows progress).
     */
    fun transcribeWavResult(
        wavFile: File,
        language: TranscriptionLanguage,
        verifyIntegrity: Boolean = true,
        isCancelled: () -> Boolean = { false },
        onProgress: (segmentIndex: Int, segmentCount: Int) -> Unit = { _, _ -> },
    ): TranscriptionOutcome {
        check(modelManager.isInstalled()) {
            "Speech model is not downloaded yet. Download it first, then transcribe."
        }
        if (verifyIntegrity) {
            check(modelManager.verifyIntegrity()) {
                "The speech model files are incomplete or corrupted " +
                    "(SHA-256 mismatch). Delete the model and download it again."
            }
        }

        val isParakeet = spec.id == ModelSpec.parakeet.id
        val config = if (isParakeet) buildParakeetConfig() else buildConfig(language)
        val totalSamples =
            ((wavFile.length() - AudioSegmenter.WAV_HEADER_BYTES).coerceAtLeast(0) / 2)
                .toInt()
        require(totalSamples > 0) { "The extracted audio is empty." }

        // Segmentation is pure CPU work (no native model). If the job is
        // already canceled or there is no speech, the recognizer is never
        // loaded at all.
        val frameRms = AudioSegmenter.computeFrameRms(wavFile, totalSamples)
        val ranges = if (isParakeet) {
            AudioSegmenter.parakeetSegments(frameRms, totalSamples)
                .ifEmpty { AudioSegmenter.fallbackWindows(totalSamples) }
        } else {
            val hasSpeech = frameRms.any { it >= AudioSegmenter.SPEECH_RMS }
            if (hasSpeech) {
                AudioSegmenter.segments(frameRms, totalSamples)
                    .ifEmpty { AudioSegmenter.fallbackWindows(totalSamples) }
            } else {
                emptyList()
            }
        }
        Diagnostics.jobStart(spec.id, language, ranges.size, totalSamples)

        if (ranges.isEmpty() || isCancelled()) {
            return TranscriptionOutcome(text = "", canceled = isCancelled())
        }

        try {
            // Lazy model load: the first (and only) load for this job.
            val recognizer = holder.getOrCreate { OfflineRecognizer(null, config) }
            val buffer = ByteArray(
                AudioSegmenter.MAX_CHUNK_SECONDS * AudioSegmenter.SAMPLE_RATE * 2
            )
            val results = mutableListOf<String>()
            var canceled = false
            var emptySegments = 0

            RandomAccessFile(wavFile, "r").use { raf ->
                for ((index, range) in ranges.withIndex()) {
                    if (isCancelled()) {
                        canceled = true
                        break
                    }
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
                    // Parakeet needs gain-normalized, 16 kHz mono input; the
                    // Whisper path keeps the raw samples.
                    val audio = if (isParakeet) {
                        AudioSegmenter.normalizeGain(floats)
                    } else {
                        floats
                    }

                    val stream = recognizer.createStream()
                    try {
                        stream.acceptWaveform(audio, AudioSegmenter.SAMPLE_RATE)
                        recognizer.decode(stream)
                        val text = recognizer.getResult(stream).text.trim()
                        if (text.isEmpty()) emptySegments++
                        Diagnostics.segment(index + 1, ranges.size, range, text)
                        if (text.isNotEmpty()) results.add(text)
                    } catch (e: Exception) {
                        Log.e(Diagnostics.TAG, "segment ${index + 1} decode failed", e)
                        throw e
                    } finally {
                        stream.release()
                    }
                }
            }
            val text = results.joinToString(" ").trim()
            Diagnostics.jobDone(spec.id, language, ranges.size, emptySegments, text, canceled)
            return TranscriptionOutcome(text = text, canceled = canceled)
        } finally {
            // If the Transcriber owns the holder, release it here. If the
            // caller (service) owns it, that owner releases it in its own
            // finally block.
            if (ownHolder) holder.release()
        }
    }

    private fun buildParakeetConfig(): OfflineRecognizerConfig {
        val dir = modelManager.modelDir
        // NVIDIA Parakeet TDT 0.6B v2 int8: nemo_transducer with external
        // encoder weights beside the graph. The vendored sherpa-onnx 1.12.29
        // Kotlin binding has no ORT session-options field, so provider="cpu"
        // is used; ort.config (disable_prepacking=1) is stored beside the
        // model and should be loaded/auto-detected by the native build. If a
        // future binding supports provider="cpu:<ort.config path>", switch
        // to it and validate peak memory on-device.
        return OfflineRecognizerConfig(
            featConfig = FeatureConfig(
                sampleRate = AudioSegmenter.SAMPLE_RATE,
                featureDim = 80,
            ),
            modelConfig = OfflineModelConfig(
                modelType = "nemo_transducer",
                transducer = OfflineTransducerModelConfig(
                    encoder = File(dir, "encoder.int8.onnx").absolutePath,
                    decoder = File(dir, "decoder.int8.onnx").absolutePath,
                    joiner = File(dir, "joiner.int8.onnx").absolutePath,
                ),
                tokens = File(dir, "tokens.txt").absolutePath,
                numThreads = 2,
                debug = false,
                provider = "cpu",
            ),
            decodingMethod = "greedy_search",
            maxActivePaths = 4,
        )
    }

    private fun buildConfig(language: TranscriptionLanguage): OfflineRecognizerConfig {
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

        return OfflineRecognizerConfig(
            featConfig = FeatureConfig(
                sampleRate = AudioSegmenter.SAMPLE_RATE,
                featureDim = 80,
            ),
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
    }
}