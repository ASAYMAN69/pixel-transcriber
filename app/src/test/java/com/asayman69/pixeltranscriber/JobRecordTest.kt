package com.asayman69.pixeltranscriber

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class JobRecordTest {
    private fun sample() = JobRecord(
        id = "job-1",
        inputName = "meeting.wav",
        inputPath = "/data/data/com.asayman69.pixeltranscriber/files/jobs/job-1/input.bin",
        modelId = "parakeet-tdt-0.6b-v2-int8",
        language = "en",
        status = JobStatus.RUNNING,
        phase = JobPhase.TRANSCRIBING,
        createdAt = 1_000L,
        updatedAt = 2_000L,
        totalSegments = 10,
        processedSegments = 4,
    )

    @Test
    fun `progress fraction is processed over total`() {
        assertEquals(0.4f, sample().progressFraction, 0.0001f)
    }

    @Test
    fun `progress fraction is zero without a total or with an empty total`() {
        val noTotal = sample().copy(totalSegments = null)
        assertEquals(0f, noTotal.progressFraction, 0.0001f)

        val zeroTotal = sample().copy(totalSegments = 0)
        assertEquals(0f, zeroTotal.progressFraction, 0.0001f)
    }

    @Test
    fun `progress fraction is clamped to one`() {
        assertEquals(1f, sample().copy(processedSegments = 42).progressFraction, 0.0001f)
    }

    @Test
    fun `isRunning is true only while running`() {
        assertTrue(sample().isRunning)
        assertFalse(sample().copy(status = JobStatus.FINISHED).isRunning)
        assertFalse(sample().copy(status = JobStatus.CANCELED).isRunning)
        assertFalse(sample().copy(status = JobStatus.FAILED).isRunning)
    }

    @Test
    fun `copyWith changes only the fields it is given`() {
        val updated = sample().copyWith(
            status = JobStatus.FINISHED,
            resultText = "hello",
            resultPath = "/transcripts/job-1.txt",
            error = null,
            updatedAt = 3_000L,
        )

        assertEquals(JobStatus.FINISHED, updated.status)
        assertEquals(JobPhase.TRANSCRIBING, updated.phase)
        assertEquals("meeting.wav", updated.inputName)
        assertEquals("job-1", updated.id)
        assertEquals("hello", updated.resultText)
        assertEquals("/transcripts/job-1.txt", updated.resultPath)
        assertFalse(updated.partial)
        assertNull(updated.error)
        assertEquals(3_000L, updated.updatedAt)
        assertEquals(1_000L, updated.createdAt)
        assertEquals(4, updated.processedSegments)
        assertEquals(10, updated.totalSegments)
    }

    @Test
    fun `copyWith defaults keep the previous values`() {
        val updated = sample().copyWith(updatedAt = 4_000L)

        assertEquals(JobStatus.RUNNING, updated.status)
        assertEquals("job-1", updated.id)
        assertEquals(4_000L, updated.updatedAt)
    }
}