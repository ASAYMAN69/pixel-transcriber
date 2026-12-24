package com.asayman69.pixeltranscriber

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelSpecTest {
    @Test
    fun totalSize_matchesUpstreamInt8Files() {
        // base-encoder.int8.onnx (29,120,534) + base-decoder.int8.onnx
        // (130,672,026) + base-tokens.txt (816,730)
        assertEquals(160_609_290L, ModelSpec.TOTAL_SIZE_BYTES)
    }

    @Test
    fun fileNames_haveNoPathSeparators() {
        ModelSpec.FILES.forEach { spec ->
            assertTrue(spec.fileName, !spec.fileName.contains('/'))
            assertTrue(spec.fileName, !spec.fileName.contains('\\'))
            assertEquals(64, spec.expectedSha256.length)
        }
    }

    @Test
    fun urlsPointAtHuggingFaceWhisperBaseRepo() {
        ModelSpec.FILES.forEach { spec ->
            assertTrue(
                spec.url,
                spec.url.startsWith(
                    "https://huggingface.co/csukuangfj/sherpa-onnx-whisper-base/resolve/main/"
                )
            )
        }
    }

    @Test
    fun languageMapping_autoIsEmpty_soWhisperDetects() {
        assertEquals("", TranscriptionLanguage.AUTO.whisperCode)
        assertEquals("en", TranscriptionLanguage.ENGLISH.whisperCode)
        assertEquals("hi", TranscriptionLanguage.HINDI.whisperCode)
    }

    @Test
    fun wavHeader_is44BytesWithCorrectSizes() {
        val header = WavWriter.wavHeader(dataBytes = 320_000, sampleRate = 16_000)
        assertEquals(44, header.size)
        assertEquals("RIFF", String(header, 0, 4))
        assertEquals("WAVE", String(header, 8, 4))
        // data size at offset 40, little-endian
        val dataSize = (header[40].toInt() and 0xFF) or
            ((header[41].toInt() and 0xFF) shl 8) or
            ((header[42].toInt() and 0xFF) shl 16) or
            ((header[43].toInt() and 0xFF) shl 24)
        assertEquals(320_000, dataSize)
    }

    @Test
    fun formatSize_scalesUnits() {
        assertEquals("512 B", ModelSpec.formatSize(512))
        assertTrue(ModelSpec.formatSize(160_609_290L).contains("MB"))
    }
}
