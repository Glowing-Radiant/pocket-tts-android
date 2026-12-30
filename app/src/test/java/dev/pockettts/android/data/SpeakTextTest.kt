package dev.pockettts.android.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SpeakTextTest {
    @Test fun examplesAreInTheLanguageOfTheModel() {
        assertEquals(5, SpeakText.examples("english_2026-04").size)
        for (b in Catalog.bundles) {
            val e = SpeakText.examples(b.id)
            assertTrue(b.id, e.size >= 2 && e.all { it.text.isNotBlank() })
            assertEquals(e.size, e.map { it.title }.toSet().size)
            if (b.locale.language != "en") assertFalse(b.id, e.any { it.text in SpeakText.examples("english_2026-04").map { x -> x.text } })
        }
        assertTrue(SpeakText.examples("hindi").all { x -> x.text.any { it in 'ऀ'..'ॿ' } })
    }

    @Test fun audioIsNamedAfterItsFirstWords() {
        assertEquals("Hello there", SpeakText.audioName("Hello there."))
        assertEquals("Once upon a time, in a village at the", SpeakText.audioName("Once upon a time, in a village at the edge of a great forest"))
        assertEquals("नमस्ते दोस्त", SpeakText.audioName("नमस्ते\nदोस्त"))
        assertEquals("Pocket TTS", SpeakText.audioName("  "))
        assertEquals("Pocket TTS", SpeakText.audioName("..."))
        assertEquals("a_b_c", SpeakText.audioName("a/b:c?"))
        assertFalse(SpeakText.audioName("../../etc/passwd").contains('/'))
        assertEquals(60, SpeakText.audioName("x".repeat(500)).length)
        assertFalse(SpeakText.audioName("x" + "😀".repeat(100)).last().isHighSurrogate())
    }
}
