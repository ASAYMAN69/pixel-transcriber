package com.asayman69.pixeltranscriber

import org.junit.Assert.assertEquals
import org.junit.Test

class TranscriptionLanguageTest {
    @Test
    fun englishIsTheOnlyLanguage() {
        assertEquals("English", TranscriptionLanguage.ENGLISH.displayName)
        assertEquals("en", TranscriptionLanguage.ENGLISH.whisperCode)
        assertEquals(1, TranscriptionLanguage.entries.size)
    }

    @Test
    fun deprecatedLanguagesAndAutoFallBackToEnglish() {
        // Hindi/Bengali/auto were removed from the UI for this English-only
        // build; any stored/legacy code resolves to English rather than
        // silently using another language.
        assertEquals(TranscriptionLanguage.ENGLISH, languageFromWhisperCode("bn"))
        assertEquals(TranscriptionLanguage.ENGLISH, languageFromWhisperCode("hi"))
        assertEquals(TranscriptionLanguage.ENGLISH, languageFromWhisperCode(""))
    }
}