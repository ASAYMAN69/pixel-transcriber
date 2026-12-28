package com.asayman69.pixeltranscriber

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ParakeetSegmenterTest {
    private fun frames(amplitude: Float, seconds: Int): FloatArray =
        FloatArray(seconds * 1000 / AudioSegmenter.HOP_MS) { amplitude }

    private fun concatenated(vararg parts: FloatArray): FloatArray =
        FloatArray(parts.sumOf { it.size }).also { out ->
            var offset = 0
            parts.forEach { part ->
                part.copyInto(out, offset)
                offset += part.size
            }
        }

    @Test
    fun `short utterance stays one chunk`() {
        // 4 s of speech, 10 ms hop / 30 ms frames.
        val rms = frames(0.05f, 4)
        val chunks = AudioSegmenter.parakeetSegments(rms, rms.size * AudioSegmenter.HOP_SAMPLES)
        assertEquals(1, chunks.size)
        val seconds = (chunks[0].last - chunks[0].first) / AudioSegmenter.SAMPLE_RATE
        assertTrue(seconds in 3..5)
    }

    @Test
    fun `long region splits at the silence into 10-30 s chunks`() {
        // 12 s speech, 1 s silence at ~12 s, 27 s speech.
        val speech = frames(0.05f, 12)
        val silence = frames(0f, 1)
        val tail = frames(0.05f, 27)
        val rms = concatenated(speech, silence, tail)
        val totalSamples = rms.size * AudioSegmenter.HOP_SAMPLES
        val chunks = AudioSegmenter.parakeetSegments(rms, totalSamples)

        assertTrue(chunks.size >= 2)
        chunks.forEach { chunk ->
            val seconds = (chunk.last - chunk.first) / AudioSegmenter.SAMPLE_RATE
            assertTrue("chunk too short: $seconds", seconds >= 9)
            assertTrue("chunk too long: $seconds", seconds <= 31)
        }
        // The first chunk should end around the 12 s silence (within a few
        // frames), not at an arbitrary fixed boundary.
        val firstEndSeconds = (chunks[0].last - chunks[0].first) / AudioSegmenter.SAMPLE_RATE
        assertTrue("first chunk should end near the pause, was $firstEndSeconds", firstEndSeconds in 10..16)
    }

    @Test
    fun `no speech yields no chunks`() {
        val rms = FloatArray(500) { 0f }
        assertTrue(AudioSegmenter.parakeetSegments(rms, rms.size * AudioSegmenter.HOP_SAMPLES).isEmpty())
    }

    @Test
    fun `quiet audio is normalized up and loud audio is left alone`() {
        val quiet = FloatArray(16000) { 0.001f } // ~ -60 dBFS
        val normalized = AudioSegmenter.normalizeGain(quiet)
        assertTrue("should scale quiet audio", normalized[0] > quiet[0])
        assertTrue("bounded gain", normalized[0] <= 0.001f * 20f + 0.001f)

        val loud = FloatArray(16000) { 0.5f }
        val same = AudioSegmenter.normalizeGain(loud)
        assertEquals(loud[0], same[0], 0.0001f)
    }
}