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

    /**
     * Parakeet chunking: split at pauses into 15–20 s target chunks with a
     * hard max of 30 s and a 10 s minimum. Never fixed windows: a region is
     * cut at its quietest frame inside the target window, and a region with
     * no usable pause is split at its lowest-energy frame (still not an
     * arbitrary grid). Short natural utterances are kept whole.
     */
    fun parakeetSegments(frameRms: FloatArray, totalSamples: Int): List<IntRange> {
        if (frameRms.isEmpty() || totalSamples <= 0) return emptyList()
        val speech = BooleanArray(frameRms.size) { frameRms[it] >= SPEECH_RMS }
        if (speech.none()) return emptyList()

        val target = (20 * SAMPLE_RATE).toInt()
        val hardMax = (30 * SAMPLE_RATE).toInt()
        val minChunk = (10 * SAMPLE_RATE).toInt()
        val result = mutableListOf<IntRange>()

        // First collect speech regions (merging short gaps, ignoring blips).
        data class Region(val start: Int, val end: Int)
        val regions = mutableListOf<Region>()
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
                    if (k - j <= maxGapFrames) j = k else break
                }
            }
            val start = startFrame * HOP_SAMPLES
            val end = minOf(
                totalSamples,
                (lastSpeechFrame + 1) * HOP_SAMPLES + FRAME_SAMPLES
            )
            if (end - start >= minSpeechSamples) regions.add(Region(start, end))
            i = j
        }

        fun quietestFrame(fromSample: Int, toSample: Int): Int {
            val first = (fromSample / HOP_SAMPLES).coerceIn(0, frameRms.lastIndex)
            val last = (toSample - 1).coerceIn(0, frameRms.lastIndex)
            var best = first
            for (f in first..last) if (frameRms[f] < frameRms[best]) best = f
            return best
        }

        for (region in regions) {
            val length = region.end - region.start
            if (length <= target) {
                result.add(region.start until region.end)
                continue
            }
            if (length <= hardMax) {
                // Split once at the quietest frame that leaves >= minChunk on
                // both sides; otherwise keep one chunk (still <= 30 s).
                val candidateFrame = quietestFrame(
                    region.start + minChunk,
                    region.end - minChunk,
                )
                val candidate = (candidateFrame + 1) * HOP_SAMPLES
                if (candidate - region.start >= minChunk &&
                    region.end - candidate >= minChunk
                ) {
                    result.add(region.start until candidate)
                    result.add(candidate until region.end)
                } else {
                    result.add(region.start until region.end)
                }
                continue
            }
            // Longer than 30 s: walk with a 20 s target, splitting at quiet
            // frames and never exceeding the 30 s hard max.
            var chunkStart = region.start
            while (chunkStart < region.end) {
                var chunkEnd = minOf(chunkStart + target, region.end)
                if (chunkEnd < region.end) {
                    val from = chunkStart + minChunk
                    val to = (chunkEnd - minChunk).coerceAtLeast(chunkStart + minChunk)
                    val candidateFrame = quietestFrame(from, to)
                    val candidate = (candidateFrame + 1) * HOP_SAMPLES
                    if (candidate - chunkStart >= minChunk &&
                        chunkEnd - candidate >= minChunk
                    ) {
                        chunkEnd = candidate
                    }
                }
                if (chunkEnd - chunkStart > hardMax) {
                    chunkEnd = minOf(chunkStart + hardMax, region.end)
                }
                result.add(chunkStart until chunkEnd)
                chunkStart = chunkEnd
            }
        }
        return result
    }

    /**
     * Normalize quiet audio toward [targetRms] (bounded by [maxGain]) and
     * clamp to [-1, 1]. Loud audio is returned unchanged. Pure Kotlin.
     */
    fun normalizeGain(
        samples: FloatArray,
        targetRms: Float = 0.05f,
        maxGain: Float = 20f,
    ): FloatArray {
        if (samples.isEmpty()) return samples
        var sumSquares = 0.0
        var peak = 0.0
        for (s in samples) {
            val v = s.toDouble()
            sumSquares += v * v
            val a = if (v < 0) -v else v
            if (a > peak) peak = a
        }
        if (peak >= 0.99) return samples
        val rms = sqrt(sumSquares / samples.size).toFloat()
        if (rms <= 0f) return samples
        val gain = if (rms >= targetRms) 1f else (targetRms / rms).coerceAtMost(maxGain)
        if (gain <= 1f) return samples
        return FloatArray(samples.size) { (samples[it] * gain).coerceIn(-1f, 1f) }
    }
}