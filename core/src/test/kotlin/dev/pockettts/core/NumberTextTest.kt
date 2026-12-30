package dev.pockettts.core

import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

class NumberTextTest {
    /** Stands in for Android's speller: 45 becomes [45], written with letters on the way as real words have no digits. */
    private fun say(language: String, text: String, known: String = "") =
        NumberText(language, NumberText.digitNames(language)) { n ->
            "<" + n.toPlainString().map { if (it.isDigit()) 'Q' + (it - '0') else if (it == '.') '_' else it }.joinToString("") + ">"
        }.apply(text) { it in known }.replace(Regex("<([^>]*)>")) { m ->
            "[" + m.groupValues[1].map { if (it in 'Q'..'Z') '0' + (it - 'Q') else if (it == '_') '.' else it }.joinToString("") + "]"
        }

    @Test
    fun polish() {
        assertEquals("Masz [3] nowe wiadomości.", say("pl", "Masz 3 nowe wiadomości."))
        assertEquals("Jest [7] [45], bateria [50] procent.", say("pl", "Jest 7:45, bateria 50%."))
        assertEquals("[10] [0] [5]", say("pl", "10:05"))
        assertEquals("[3.5] i [1234567.25]", say("pl", "3,5 & 1.234.567,25"))
        assertEquals("[12500] euro", say("pl", "12\u00A0500 €"))
        assertEquals("[5] dolarów", say("pl", "$5"))
        assertEquals("[6] [0] [1] [2] [3] [4] [5] [6] [7]", say("pl", "601234567"))
        assertEquals("[24] [12] [2026]", say("pl", "24.12.2026"))
        assertEquals("Temperatura [-5] stopni", say("pl", "Temperatura -5 stopni"))
        assertEquals("[10]-[12]", say("pl", "10-12").replace(" ", ""))
        assertEquals("jan małpa example.com", say("pl", "jan@example.com"))
        assertEquals("A&B", say("pl", "A&B", known = "&"))
        assertEquals("Bez zmian - tutaj: tak!", say("pl", "Bez zmian - tutaj: tak!"))
        assertEquals("Wifi [5] GHz, mp [3]", say("pl", "Wifi 5GHz, mp3"))
    }

    @Test
    fun otherLanguages() {
        assertEquals("Es ist [7] Uhr [45].", say("de", "Es ist 7:45."))
        assertEquals("[10] heures", say("fr", "10:00"))
        assertEquals("[3] संदेश, [123456] रुपये, [45.5] प्रतिशत", say("hi", "३ संदेश, ₹1,23,456, 45.5%"))
        assertEquals("రెండు ఐదు శాతం", say("te", "25%"))
        assertEquals("ehuneko bost zero", say("eu", "50%"))
        assertEquals("మైనస్ మూడు పాయింట్ ఐదు", say("te", "-3.5"))
        assertEquals("hiru koma bost", say("eu", "3,5"))
    }

    /** English and the Indian model learned digits, the others did not. */
    @Test
    fun onlyModelsWithoutDigitsNeedIt() {
        val root = System.getenv("POCKET_TTS_MODELS")?.takeIf { it.isNotEmpty() }?.let(::File)
        assumeTrue(root?.isDirectory == true)
        val expected = mapOf("polish" to false, "german" to false, "spanish" to false, "indic" to true, "english_2026-10_wer_rl" to true, "english_18m_refl_2026-10" to true)
        for ((dir, reads) in expected) {
            val f = File(root, "$dir/tokenizer.model").takeIf { it.exists() } ?: continue
            assertEquals(dir, reads, SentencePieceTokenizer.load(f).let { t -> ('0'..'9').all { t.knows(it) } })
        }
    }
}
