package dev.pockettts.core

import org.junit.Assert.assertEquals
import org.junit.Test

class TextProcessorTest {
    @Test
    fun prepareCapitalisesAndPunctuates() {
        assertEquals("Hello world.", TextProcessor.prepare("hello world")!!.text)
        assertEquals("\"Hello,\" she said.", TextProcessor.prepare("\"hello,\" she said")!!.text)
        assertEquals("Wait.", TextProcessor.prepare("wait,")!!.text)
        assertEquals("Really?", TextProcessor.prepare("really?")!!.text)
        assertEquals(3, TextProcessor.prepare("one two")!!.framesAfterEosGuess)
        assertEquals(1, TextProcessor.prepare("one two three four five")!!.framesAfterEosGuess)
        assertEquals(null, TextProcessor.prepare("   "))
    }

    @Test
    fun sentencesRespectTitlesAndDecimals() {
        val s = TextProcessor.splitSentences("Dr. Smith paid 3.50 dollars. Then he left! Did he? Yes.")
        assertEquals(listOf("Dr. Smith paid 3.50 dollars.", "Then he left!", "Did he?", "Yes."), s)
    }

    @Test
    fun chunksStayUnderLimit() {
        val words = (1..120).joinToString(" ") { "word$it" }
        val chunks = TextProcessor.splitIntoChunks("$words. Short one.", 20) { it.split(' ').size }
        chunks.forEach { assert(it.split(' ').size <= 20) { it } }
        assertEquals(words.split(' ').size + 2, chunks.sumOf { it.split(' ').size })
    }

    @Test
    fun replacementsApplyForGerman() {
        val p = TextProcessor.prepare("„Hallo“ – sagte er", replaceCharacters = TextProcessor.replacementsFor("german"))
        assertEquals("Hallo , sagte er.", p!!.text)
    }
}
