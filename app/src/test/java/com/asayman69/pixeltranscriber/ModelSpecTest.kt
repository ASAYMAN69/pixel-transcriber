package com.asayman69.pixeltranscriber

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelSpecTest {
    @Test
    fun defaultModel_isTurbo() {
        assertSame(ModelSpec.whisperTurbo, ModelSpec.DEFAULT)
        assertTrue(ModelSpec.DEFAULT.isDefault)
        assertEquals("whisper-turbo", ModelSpec.DEFAULT.id)
        assertEquals(3, ModelSpec.ALL.size)
    }

    @Test
    fun totals_matchUpstreamInt8Files() {
        // turbo-encoder (674,716,297) + turbo-decoder (361,080,764) +
        // turbo-tokens (816,730)
        assertEquals(1_036_613_791L, ModelSpec.whisperTurbo.totalSizeBytes)
        // large-v3-encoder (766,671,985) + large-v3-decoder
        // (1,008,265,203) + large-v3-tokens (816,730)
        assertEquals(1_775_753_918L, ModelSpec.whisperLargeV3.totalSizeBytes)
        // base-encoder (29,120,534) + base-decoder (130,672,026) +
        // base-tokens (816,730)
        assertEquals(160_609_290L, ModelSpec.whisperBase.totalSizeBytes)
    }

    @Test
    fun fileNames_haveNoPathSeparatorsAndHashesAreSha256Hex() {
        ModelSpec.ALL.forEach { spec ->
            spec.files.forEach { file ->
                assertFalse(file.fileName, file.fileName.contains('/'))
                assertFalse(file.fileName, file.fileName.contains('\\'))
                assertTrue(
                    file.fileName,
                    file.expectedSha256.matches(Regex("^[0-9a-f]{64}$"))
                )
            }
        }
    }

    @Test
    fun urlsPointAtEachModelsOwnHuggingFaceRepo() {
        val expectedRepos = mapOf(
            "whisper-turbo" to "csukuangfj/sherpa-onnx-whisper-turbo",
            "whisper-large-v3" to "csukuangfj/sherpa-onnx-whisper-large-v3",
            "whisper-base" to "csukuangfj/sherpa-onnx-whisper-base",
        )
        ModelSpec.ALL.forEach { spec ->
            val repo = expectedRepos[spec.id]
            assertTrue("unknown model id ${spec.id}", repo != null)
            spec.files.forEach { file ->
                assertTrue(
                    file.url(repo!!),
                    file.url(repo!!).startsWith(
                        "https://huggingface.co/$repo/resolve/main/${file.fileName}"
                    )
                )
            }
        }
    }

    @Test
    fun fromId_knownAndUnknown() {
        assertSame(ModelSpec.whisperLargeV3, ModelSpec.fromId("whisper-large-v3"))
        assertNull(ModelSpec.fromId("does-not-exist"))
        assertNull(ModelSpec.fromId(null))
    }

    @Test
    fun tokensFileIsSharedAcrossWhisperModels() {
        val hash = ModelSpec.whisperTurbo.files
            .first { it.fileName.endsWith(".txt") }
            .expectedSha256
        ModelSpec.ALL.forEach { spec ->
            val tokens = spec.files.first { it.fileName.endsWith(".txt") }
            assertEquals(hash, tokens.expectedSha256)
            assertEquals(816_730L, tokens.expectedSizeBytes)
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
    fun formatSize_usesDecimalUnits() {
        assertEquals("512 B", ModelSpec.formatSize(512))
        assertEquals("160.61 MB", ModelSpec.formatSize(160_609_290L))
        assertEquals("1.04 GB", ModelSpec.formatSize(1_036_613_791L))
        assertEquals("1.78 GB", ModelSpec.formatSize(1_775_753_918L))
    }
}