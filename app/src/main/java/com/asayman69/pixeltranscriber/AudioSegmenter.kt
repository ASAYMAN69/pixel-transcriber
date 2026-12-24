package com.asayman69.pixeltranscriber

import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.sqrt

/**
 * Energy-based segmentation for Whisper.
 *
 * Why this exists: sherpa-onnx's Whisper backend only exposes 30-second
 * windows and greedy search, and it hallucinates/loops when fed long
 * stretches of silence or noise. A plain "cut every 30 s" pipeline can
 * hand the model a window that is mostly silence, which is exactly the
 * situation that produces text like "aeith aaeith ...".
 *
 * This is a small, dependency-free voice-activity splitter:
 *  - frame RMS over 30 ms frames, 10 ms hop,
 *  - a frame is speech when its RMS >= -60 dBFS (1e-3),
 *  - short silences (<= 0.7 s) inside a sentence are kept together,
 *  - very short blips (< 0.3 s) are ignored,
 *  - any resulting region longer than 30 s is split at its quietest point
 *    (with at least 10 s on each side), so every decode call stays within
 *    the model's native window,
 *  - if there is no speech at all, the caller gets no segments and can
 *    report "no speech detected".
 *
 * Pure Kotlin (no Android types) so it is unit-testable on the JVM.
 * The audio is read twice: once to measure frames, once to decode the
 * selected ranges. Both passes stream, so memory stays bounded.
 */
internal object AudioSegmenter {
    const val SAMPLE_RATE = 16_000
    const val FRAME_MS = 30
    const val HOP_MS = 10

    val FRAME_SAMPLES: Int = FRAME_MS * SAMPLE_RATE / 1000
    val HOP_SAMPLES: Int = HOP_MS * SAMPLE_RATE / 1000

    /** -60 dBFS. Phone-mic speech is normally well above this. */
    const val SPEECH_RMS = 1e-3f

    const val MIN_SPEECH_MS = 300L
    const val MAX_GAP_MS = 700L
    const val MAX_CHUNK_SECONDS = 30
    const val MIN_CHUNK_SECONDS = 10

    /** Canonical PCM16 WAV header written by WavWriter. */
    const val WAV_HEADER_BYTES = 44

    private val minSpeechSamples: Long = MIN_SPEECH_MS * SAMPLE_RATE / 1000
    private val maxChunkSamples: Int = MAX_CHUNK_SECONDS * SAMPLE_RATE
    private val minChunkSamples: Int = MIN_CHUNK_SECONDS * SAMPLE_RATE
    private val maxGapFrames: Int =
        (MAX_GAP_MS * SAMPLE_RATE / 1000 / HOP_SAMPLES).toInt()

    /** Frames are [i * HOP_SAMPLES, i * HOP_SAMPLES + FRAME_SAMPLES). */
    fun computeFrameRms(file: File, totalSamples: Int): FloatArray {
        if (totalSamples <= 0) return FloatArray(0)
        if (totalSamples < FRAME_SAMPLES) {
            return floatArrayOf(rmsOfRange(file, 0, totalSamples))
        }
        val frameCount = (totalSamples - FRAME_SAMPLES) / HOP_SAMPLES + 1
        val rms = FloatArray(frameCount)
        val window = FloatArray(FRAME_SAMPLES)
        var windowFill = 0
        var frameIndex = 0
        val readBytes = ByteArray(HOP_SAMPLES * 2)
        val shorts = ShortArray(HOP_SAMPLES)

        RandomAccessFile(file, "r").use { raf ->
            raf.seek(WAV_HEADER_BYTES.toLong())
            var filePos = 0
            while (filePos < totalSamples) {
                val want = minOf(HOP_SAMPLES, totalSamples - filePos).toInt()
                var got = 0
                while (got < want * 2) {
                    val n = raf.read(readBytes, got, want * 2 - got)
                    if (n < 0) break
                    got += n
                }
                if (got == 0) break
                val count = got / 2
                ByteBuffer.wrap(readBytes, 0, got)
                    .order(ByteOrder.LITTLE_ENDIAN)
                    .asShortBuffer().get(shorts, 0, count)
                for (i in 0 until count) {
                    window[windowFill++] = shorts[i] / 32768f
                    if (windowFill == FRAME_SAMPLES) {
                        var sumSquares = 0.0
                        for (s in window) {
                            val v = s.toDouble()
                            sumSquares += v * v
                        }
                        rms[frameIndex++] = sqrt(sumSquares / FRAME_SAMPLES).toFloat()
                        // Slide the window by one hop.
                        System.arraycopy(
                            window, HOP_SAMPLES, window, 0,
                            FRAME_SAMPLES - HOP_SAMPLES
                        )
                        windowFill = FRAME_SAMPLES - HOP_SAMPLES
                    }
                }
                filePos += count
            }
        }
        return rms
    }

    private fun rmsOfRange(file: File, startSample: Int, endSample: Int): Float {
        if (endSample <= startSample) return 0f
        val bytes = ByteArray((endSample - startSample) * 2)
        val shorts = ShortArray(endSample - startSample)
        var offset = 0
        RandomAccessFile(file, "r").use { raf ->
            raf.seek((WAV_HEADER_BYTES + startSample * 2L).toLong())
            while (offset < bytes.size) {
                val n = raf.read(bytes, offset, bytes.size - offset)
                if (n < 0) break
                offset += n
            }
        }
        ByteBuffer.wrap(bytes, 0, offset)
            .order(ByteOrder.LITTLE_ENDIAN)
            .asShortBuffer().get(shorts)
        var sumSquares = 0.0
        for (s in shorts) {
            val v = s / 32768f
            sumSquares += v * v
        }
        return sqrt(sumSquares / shorts.size).toFloat()
    }

    /**
     * Converts frame RMS values into non-overlapping decode ranges of at
     * most [MAX_CHUNK_SECONDS] seconds, split at quiet points.
     */
    fun segments(frameRms: FloatArray, totalSamples: Int): List<IntRange> {
        if (frameRms.isEmpty() || totalSamples <= 0) return emptyList()
        val speech = BooleanArray(frameRms.size) { frameRms[it] >= SPEECH_RMS }
        if (speech.none()) return emptyList()

        val result = mutableListOf<IntRange>()
        var i = 0
        while (i < frameRms.size) {
            if (!speech[i]) {
                i++
                continue
            }
            var startFrame = i
            var lastSpeechFrame = i
            var j = i
            while (j < frameRms.size) {
                if (speech[j]) {
                    lastSpeechFrame = j
                    j++
                } else {
                    var k = j
                    while (k < frameRms.size && !speech[k]) k++
                    val gapFrames = k - j
                    if (gapFrames <= maxGapFrames) {
                        j = k // keep one segment across a short pause
                    } else {
                        break
                    }
                }
            }

            val start = startFrame * HOP_SAMPLES
            val end = minOf(
                totalSamples,
                (lastSpeechFrame + 1) * HOP_SAMPLES + FRAME_SAMPLES
            )
            if (end - start >= minSpeechSamples) {
                var segmentStart = start
                while (segmentStart < end) {
                    var segmentEnd = minOf(segmentStart + maxChunkSamples, end)
                    if (segmentEnd < end) {
                        // Split at the quietest frame in this 30 s block,
                        // but never create a chunk shorter than 10 s.
                        val firstFrame = (segmentStart / HOP_SAMPLES)
                            .coerceIn(0, frameRms.lastIndex)
                        val lastFrame = (segmentEnd - 1) / HOP_SAMPLES
                            .coerceIn(0, frameRms.lastIndex)
                        var bestFrame = firstFrame
                        for (f in firstFrame..lastFrame) {
                            if (frameRms[f] < frameRms[bestFrame]) {
                                bestFrame = f
                            }
                        }
                        val candidate = (bestFrame + 1) * HOP_SAMPLES
                        if (candidate - segmentStart >= minChunkSamples &&
                            end - candidate >= minChunkSamples
                        ) {
                            segmentEnd = candidate
                        }
                    }
                    result.add(segmentStart until segmentEnd)
                    segmentStart = segmentEnd
                }
            }
            i = j
        }
        return result
    }

    /** Fallback when the VAD finds no usable speech region. */
    fun fallbackWindows(totalSamples: Int): List<IntRange> {
        if (totalSamples <= 0) return emptyList()
        val result = mutableListOf<IntRange>()
        var start = 0
        while (start < totalSamples) {
            val end = minOf(start + maxChunkSamples, totalSamples)
            result.add(start until end)
            start = end
        }
        return result
    }
}