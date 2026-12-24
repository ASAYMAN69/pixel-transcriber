package com.asayman69.pixeltranscriber

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DownloadStateTest {
    @Test
    fun `fraction is downloaded over total`() {
        val state = DownloadState(
            modelId = "m",
            downloaded = 500,
            total = 1_000,
            currentFile = "",
            running = true,
        )
        assertEquals(0.5f, state.fraction, 0.0001f)
    }

    @Test
    fun `fraction is zero when no total is known`() {
        val state = DownloadState("m", 0, 0, "", running = true)
        assertEquals(0f, state.fraction, 0.0001f)
    }

    @Test
    fun `fraction is clamped to one`() {
        val state = DownloadState("m", 4_000, 1_000, "", running = true)
        assertEquals(1f, state.fraction, 0.0001f)
    }

    @Test
    fun `fraction ignores download errors for the bar but keeps the error`() {
        val state = DownloadState(
            modelId = "m",
            downloaded = 120,
            total = 1_000,
            currentFile = "",
            running = false,
            error = "network",
        )
        assertEquals(0.12f, state.fraction, 0.0001f)
        assertFalse(state.running)
        assertEquals("network", state.error)
        assertTrue(state.error != null)
    }
}