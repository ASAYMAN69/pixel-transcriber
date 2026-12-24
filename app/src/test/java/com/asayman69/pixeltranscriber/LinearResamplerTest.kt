package com.asayman69.pixeltranscriber

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LinearResamplerTest {
    @Test
    fun sameRate_passesSamplesThrough() {
        val resampler = LinearResampler(inputRate = 16_000, outputRate = 16_000)
        val input = floatArrayOf(0f, 0.5f, -0.5f, 1f)
        val out = resampler.process(input)
        assertEquals(4, out.size)
        assertEquals(0f, out[0], 1e-6f)
        assertEquals(0.5f, out[1], 1e-6f)
        assertEquals(-0.5f, out[2], 1e-6f)
        assertEquals(1f, out[3], 1e-6f)
    }

    @Test
    fun halfRate_decimatesByTwo() {
        val resampler = LinearResampler(inputRate = 32_000, outputRate = 16_000)
        val input = FloatArray(8) { it.toFloat() }
        val out = resampler.process(input)
        // Positions 0, 2, 4, 6 -> values 0, 2, 4, 6
        assertEquals(4, out.size)
        assertEquals(0f, out[0], 1e-6f)
        assertEquals(2f, out[1], 1e-6f)
        assertEquals(4f, out[2], 1e-6f)
        assertEquals(6f, out[3], 1e-6f)
    }

    @Test
    fun chunkedProcessing_matchesSingleChunk() {
        val input = FloatArray(10_000) { (it % 97).toFloat() / 97f }
        val single = LinearResampler(44_100)
        val singleOut = single.process(input) + single.flush()

        val chunked = LinearResampler(44_100)
        val parts = ArrayList<FloatArray>()
        var offset = 0
        while (offset < input.size) {
            val end = minOf(offset + 333, input.size)
            parts.add(chunked.process(input.copyOfRange(offset, end)))
            offset = end
        }
        parts.add(chunked.flush())
        val chunkedOut = parts.flatMap { it.toList() }.toFloatArray()

        // Chunked and single-shot must agree closely (tiny edge differences
        // at chunk boundaries are acceptable for interpolated resampling,
        // but counts must match within a few samples).
        assertTrue(
            "counts differ: single=${singleOut.size} chunked=${chunkedOut.size}",
            kotlin.math.abs(singleOut.size - chunkedOut.size) <= 2
        )
        val common = minOf(singleOut.size, chunkedOut.size)
        var maxDiff = 0f
        for (i in 0 until common) {
            maxDiff = maxOf(maxDiff, kotlin.math.abs(singleOut[i] - chunkedOut[i]))
        }
        assertTrue("maxDiff=$maxDiff", maxDiff < 0.05f)
    }

    @Test
    fun emptyInput_producesEmptyOutput() {
        val resampler = LinearResampler(48_000)
        assertEquals(0, resampler.process(FloatArray(0)).size)
        assertEquals(0, resampler.flush().size)
    }
}
