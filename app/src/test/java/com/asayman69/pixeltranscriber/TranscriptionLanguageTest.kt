package com.asayman69.pixeltranscriber

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TranscriptionLanguageTest {
    @Test
    fun bengali_mapsToWhisperBn() {
        assertEquals("Bengali", TranscriptionLanguage.BENGALI.displayName)
        assertEquals("bn", TranscriptionLanguage.BENGALI.whisperCode)
    }

    @Test
    fun autoMapsToEmpty_soWhisperDetects() {
        assertEquals("", TranscriptionLanguage.AUTO.whisperCode)
    }

    @Test
    fun existingLanguagesArePreserved() {
        assertEquals("en", TranscriptionLanguage.ENGLISH.whisperCode)
        assertEquals("hi", TranscriptionLanguage.HINDI.whisperCode)
    }

    @Test
    fun pickerOrderAndCodes() {
        // The UI renders TranscriptionLanguage.entries in this order;
        // AUTO stays first/default and Bengali is exposed with "bn".
        assertEquals(
            listOf("", "en", "hi", "bn"),
            TranscriptionLanguage.entries.map { it.whisperCode }
        )
        assertTrue(TranscriptionLanguage.entries.any { it.whisperCode == "bn" })
    }
}