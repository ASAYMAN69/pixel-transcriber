package com.asayman69.pixeltranscriber

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelSpecTest {
    @Test
    fun defaultModel_isParakeet() {
        assertSame(ModelSpec.parakeet, ModelSpec.DEFAULT)
        assertTrue(ModelSpec.DEFAULT.isDefault)
        assertEquals("parakeet-tdt-0.6b-v2-int8", ModelSpec.DEFAULT.id)
        assertEquals(2, ModelSpec.ALL.size)
    }

    @Test
    fun parakeet_archiveAndFiles_matchHandoff() {
        val p = ModelSpec.parakeet
        assertTrue(p.isArchive)
        assertEquals(482_423_982L, p.archiveSizeBytes)
        assertEquals(
            "32138e576b4f074155bb3c51f3a7c242c741948b5fce2c6e670cfbf43ccd4775",
            p.archiveSha256,
        )
        assertEquals(661_329_245L, p.totalSizeBytes)
        assertEquals(p.archiveSizeBytes + p.totalSizeBytes, p.requiredDiskBytes)
        assertEquals(6, p.files.size)
        val weights = p.files.first { it.fileName == "encoder.int8.weights" }
        assertEquals(609_820_416L, weights.expectedSizeBytes)
        assertEquals(
            "b6678f0e972a038eb45f0f891c3a6be4a810131570e1d4b4702112a7b5aacfbb",
            weights.expectedSha256,
        )
        assertTrue(p.files.any { it.fileName == "ort.config" })
        assertTrue(p.files.any { it.fileName == "encoder.int8.onnx" })
    }

    @Test
    fun totals_matchUpstreamInt8Files() {
        // parakeet extracted files: encoder 42,502,569 + weights 609,820,416 +
        // decoder 7,257,753 + joiner 1,739,080 + tokens 9,384 + ort.config 43
        assertEquals(661_329_245L, ModelSpec.parakeet.totalSizeBytes)
        // base-encoder (29,120,534) + base-decoder (130,672,026) +
        // base-tokens (816,730)
        assertEquals(160_609_290L, ModelSpec.whisperBase.totalSizeBytes)
    }

    @Test
    fun parakeetUsesOfficialArchiveUrl_baseUsesHuggingFace() {
        assertTrue(
            ModelSpec.parakeet.archiveUrl!!.endsWith(
                "sherpa-onnx-nemo-parakeet-tdt-0.6b-v2-int8.tar.bz2"
            )
        )
        assertEquals(
            "csukuangfj/sherpa-onnx-whisper-base",
            ModelSpec.whisperBase.repo,
        )
    }

    @Test
    fun fileNames_haveNoPathSeparatorsAndHashesAreSha256Hex() {
        ModelSpec.ALL.forEach { spec ->
            spec.files.forEach { file ->
                assertFalse(file.fileName, file.fileName.contains('/'))
                assertFalse(file.fileName, file.fileName.contains('\\'))
                assertTrue(
                    file.fileName,
                    file.expectedSha256.matches(Regex("^[0-9a-f]{64}$")),
                )
            }
        }
    }

    @Test
    fun fromId_knownAndUnknown() {
        assertSame(
            ModelSpec.parakeet,
            ModelSpec.fromId("parakeet-tdt-0.6b-v2-int8"),
        )
        assertSame(ModelSpec.whisperBase, ModelSpec.fromId("whisper-base"))
        assertNull(ModelSpec.fromId("does-not-exist"))
        assertNull(ModelSpec.fromId(null))
    }

    @Test
    fun parakeetTokensAreDistinctFromWhisper() {
        val parakeetTokens = ModelSpec.parakeet.files
            .first { it.fileName.endsWith(".txt") }.expectedSha256
        val baseTokens = ModelSpec.whisperBase.files
            .first { it.fileName.endsWith(".txt") }.expectedSha256
        assertNotEquals(parakeetTokens, baseTokens)
    }

    @Test
    fun catalog_hasExactlyTwoModels_noLargeV3OrTurbo() {
        assertEquals(2, ModelSpec.ALL.size)
        assertEquals(
            setOf("parakeet-tdt-0.6b-v2-int8", "whisper-base"),
            ModelSpec.ALL.map { it.id }.toSet(),
        )
        assertTrue(
            ModelSpec.ALL.none {
                it.id.contains("large", ignoreCase = true) ||
                    it.id.contains("turbo", ignoreCase = true)
            }
        )
        assertSame(ModelSpec.parakeet, ModelSpec.DEFAULT)
    }

    @Test
    fun languageMapping_englishOnly() {
        assertEquals("en", TranscriptionLanguage.ENGLISH.whisperCode)
        assertEquals(1, TranscriptionLanguage.entries.size)
        assertEquals(TranscriptionLanguage.ENGLISH, languageFromWhisperCode("en"))
        assertEquals(TranscriptionLanguage.ENGLISH, languageFromWhisperCode(""))
        assertEquals(TranscriptionLanguage.ENGLISH, languageFromWhisperCode("bn"))
        assertEquals(TranscriptionLanguage.ENGLISH, languageFromWhisperCode("hi"))
        assertEquals(TranscriptionLanguage.ENGLISH, languageFromWhisperCode("de"))
    }

    @Test
    fun wavHeader_is44BytesWithCorrectSizes() {
        val header = WavWriter.wavHeader(dataBytes = 320_000, sampleRate = 16_000)
        assertEquals(44, header.size)
        assertEquals("RIFF", String(header, 0, 4))
        assertEquals("WAVE", String(header, 8, 4))
        val dataSize = (header[40].toInt() and 0xFF) or
            ((header[41].toInt() and 0xFF) shl 8) or
            ((header[42].toInt() and 0xFF) shl 16) or
            ((header[43].toInt() and 0xFF) shl 24)
        assertEquals(320_000, dataSize)
    }

    @Test
    fun formatSize_usesDecimalUnits() {
        assertEquals("512 B", ModelSpec.formatSize(512))
        assertEquals("661.33 MB", ModelSpec.formatSize(661_329_245L))
        assertEquals("160.61 MB", ModelSpec.formatSize(160_609_290L))
    }
}