package com.asayman69.pixeltranscriber

import org.junit.Assert.assertEquals
import org.junit.Test

class LanguageMappingTest {
    @Test
    fun `english is the only language and maps from en`() {
        assertEquals("en", TranscriptionLanguage.ENGLISH.whisperCode)
        assertEquals(TranscriptionLanguage.ENGLISH, languageFromWhisperCode("en"))
    }

    @Test
    fun `deprecated hindi bengali and auto codes fall back to english`() {
        assertEquals(TranscriptionLanguage.ENGLISH, languageFromWhisperCode("hi"))
        assertEquals(TranscriptionLanguage.ENGLISH, languageFromWhisperCode("bn"))
        assertEquals(TranscriptionLanguage.ENGLISH, languageFromWhisperCode(""))
        assertEquals(TranscriptionLanguage.ENGLISH, languageFromWhisperCode("auto"))
    }

    @Test
    fun `unknown codes fall back to english instead of crashing`() {
        assertEquals(TranscriptionLanguage.ENGLISH, languageFromWhisperCode("not-a-code"))
        assertEquals(TranscriptionLanguage.ENGLISH, languageFromWhisperCode("de"))
    }
}