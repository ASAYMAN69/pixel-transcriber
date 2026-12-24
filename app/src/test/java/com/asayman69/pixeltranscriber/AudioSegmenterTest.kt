package com.asayman69.pixeltranscriber

import java.io.File
import kotlin.math.PI
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AudioSegmenterTest {
    private val sampleRate = AudioSegmenter.SAMPLE_RATE

    private fun writeToneWav(
        file: File,
        silenceBeforeSeconds: Double,
        toneSeconds: Double,
        amplitude: Float = 0.3f,
    ) {
        val silence = (silenceBeforeSeconds * sampleRate).toInt()
        val tone = (toneSeconds * sampleRate).toInt()
        val samples = FloatArray(silence + tone)
        for (i in 0 until tone) {
            samples[silence + i] =
                (amplitude * sin(i / sampleRate.toDouble() * 2.0 * PI * 440.0)).toFloat()
        }
        val writer = WavWriter(file)
        writer.writeSamples(samples)
        writer.finish()
    }

    @Test
    fun constantsDescribeNativeWindowsAndFrames() {
        assertEquals(16_000, AudioSegmenter.SAMPLE_RATE)
        assertEquals(30, AudioSegmenter.FRAME_MS)
        assertEquals(10, AudioSegmenter.HOP_MS)
        assertEquals(480, AudioSegmenter.FRAME_SAMPLES)
        assertEquals(160, AudioSegmenter.HOP_SAMPLES)
        assertEquals(30, AudioSegmenter.MAX_CHUNK_SECONDS)
        assertEquals(10, AudioSegmenter.MIN_CHUNK_SECONDS)
    }

    @Test
    fun frameRms_isNearZeroForDigitalSilence() {
        val file = File.createTempFile("silence", ".wav")
        val samples = FloatArray(sampleRate * 2) { 0f }
        val writer = WavWriter(file)
        writer.writeSamples(samples)
        writer.finish()

        val totalSamples = samples.size
        val rms = AudioSegmenter.computeFrameRms(file, totalSamples)
        assertTrue(rms.isNotEmpty())
        rms.forEach { assertEquals(0f, it, 1e-7f) }
        file.delete()
    }

    @Test
    fun frameRms_detectsToneAndSeparatesSilence() {
        val file = File.createTempFile("tone", ".wav")
        writeToneWav(file, silenceBeforeSeconds = 20.0, toneSeconds = 5.0)
        val totalSamples = ((20.0 + 5.0) * sampleRate).toInt()

        val rms = AudioSegmenter.computeFrameRms(file, totalSamples)
        val frameAt20s = 20.0 * sampleRate / AudioSegmenter.HOP_SAMPLES
        val frameInSilence = 5.0 * sampleRate / AudioSegmenter.HOP_SAMPLES
        assertTrue("tone frame RMS too low: ${rms[frameAt20s.toInt()]}", rms[frameAt20s.toInt()] > 0.05f)
        assertEquals("silence frame not silent", 0f, rms[frameInSilence.toInt()], 1e-7f)

        val segments = AudioSegmenter.segments(rms, totalSamples)
        assertEquals("expected one speech segment", 1, segments.size)
        val start = segments[0].first
        val end = segments[0].last + 1
        // ~20 s start, ~25 s end (plus one frame of tail padding).
        assertTrue("start=$start", start in (20 * sampleRate - 2000)..(20 * sampleRate + 2000))
        assertTrue("end=$end", end in (25 * sampleRate - 2000)..(25 * sampleRate + 3000))
        file.delete()
    }

    @Test
    fun allSilence_producesNoSegments() {
        val rms = FloatArray(1000) { 0f }
        assertTrue(AudioSegmenter.segments(rms, 1000 * AudioSegmenter.HOP_SAMPLES).isEmpty())
    }

    @Test
    fun shortGapInsideSpeech_isMerged() {
        // 1 s silence, 1 s speech, 0.7 s pause, 1 s speech.
        val rms = FloatArray(400) { 0f }
        for (i in 100 until 200) rms[i] = 0.5f
        for (i in 270 until 370) rms[i] = 0.5f
        val totalSamples = rms.size * AudioSegmenter.HOP_SAMPLES
        val segments = AudioSegmenter.segments(rms, totalSamples)
        assertEquals("0.7 s pause should be merged", 1, segments.size)
        assertEquals(100 * AudioSegmenter.HOP_SAMPLES, segments[0].first)
    }

    @Test
    fun longGap_splitsSpeechIntoTwoSegments() {
        // 1 s speech, 1 s gap, 1 s speech.
        val rms = FloatArray(500) { 0f }
        for (i in 100 until 200) rms[i] = 0.5f
        for (i in 300 until 400) rms[i] = 0.5f
        val segments = AudioSegmenter.segments(rms, rms.size * AudioSegmenter.HOP_SAMPLES)
        assertEquals(2, segments.size)
        assertEquals(100 * AudioSegmenter.HOP_SAMPLES, segments[0].first)
        assertEquals(300 * AudioSegmenter.HOP_SAMPLES, segments[1].first)
    }

    @Test
    fun longRegion_isSplitAtQuietPointAndRespectsMinChunk() {
        // 36 s of speech with a quiet spot at ~20 s.
        val frames = 3600
        val rms = FloatArray(frames) { 0.5f }
        rms[2000] = 0.0001f // quietest frame in the first 30 s
        val segments = AudioSegmenter.segments(rms, frames * AudioSegmenter.HOP_SAMPLES)

        assertTrue("expected a split, got ${segments.size} chunks", segments.size >= 2)
        segments.forEach { range ->
            val seconds = (range.last - range.first + 1) / sampleRate.toDouble()
            assertTrue("chunk too long: $seconds s", seconds <= 30.0 + 0.1)
            assertTrue("chunk too short: $seconds s", seconds >= 10.0 - 0.1)
        }
        // The first split should be near the quiet spot (20 s), not at 30 s.
        val firstEnd = segments[0].last + 1
        val firstSeconds = firstEnd / sampleRate.toDouble()
        assertTrue("first chunk=${firstSeconds}s, expected ~20 s", firstSeconds in 19.0..21.5)
    }

    @Test
    fun fallbackWindows_areAtMost30Seconds() {
        val totalSamples = 100 * sampleRate
        val windows = AudioSegmenter.fallbackWindows(totalSamples)
        assertEquals(4, windows.size)
        assertEquals(30 * sampleRate, windows[0].last - windows[0].first + 1)
        assertEquals(10 * sampleRate, windows[3].last - windows[3].first + 1)
        windows.forEach { range ->
            assertTrue((range.last - range.first + 1) <= 30 * sampleRate)
        }
    }

    @Test
    fun veryShortFile_producesOneFrame() {
        val file = File.createTempFile("short", ".wav")
        val writer = WavWriter(file)
        writer.writeSamples(FloatArray(100) { 0.1f })
        writer.finish()
        val rms = AudioSegmenter.computeFrameRms(file, 100)
        assertEquals(1, rms.size)
        assertTrue(rms[0] > 0.05f)
        file.delete()
    }

    @Test
    fun silenceThreshold_isReasonable() {
        // SPEECH_RMS is -60 dBFS (1e-3): quieter is silence, louder is speech.
        assertTrue(1e-4f < AudioSegmenter.SPEECH_RMS)
        assertFalse(0.01f < AudioSegmenter.SPEECH_RMS)
        val rms = FloatArray(500) { 0f }
        for (i in 100 until 400) rms[i] = 0.01f // ~3 s of speech
        val segments = AudioSegmenter.segments(rms, rms.size * AudioSegmenter.HOP_SAMPLES)
        assertEquals(1, segments.size)
    }
}