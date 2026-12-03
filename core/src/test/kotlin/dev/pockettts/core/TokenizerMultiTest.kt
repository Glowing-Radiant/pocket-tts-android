package dev.pockettts.core

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/** Token ids of the BPE + nmt_nfkc tokenizers (and unigram ones) against Python sentencepiece. */
class TokenizerMultiTest {
    @Test
    fun matchesSentencePieceForEveryModel() {
        val root = System.getenv("POCKET_TTS_MODELS")?.takeIf { it.isNotEmpty() }?.let(::File)
        val golden = System.getenv("POCKET_TTS_GOLDEN")?.takeIf { it.isNotEmpty() }?.let { File(it, "tok_multi.json") }
        assumeTrue(root?.isDirectory == true && golden?.exists() == true)
        val g = Json.parseToJsonElement(golden!!.readText(Charsets.UTF_8)).jsonObject
        var checked = 0
        val failures = ArrayList<String>()
        for ((lang, cases) in g) {
            val tok = SentencePieceTokenizer.load(File(root, "$lang/tokenizer.model"))
            for ((text, ids) in cases.jsonObject) {
                val expected = ids.jsonArray.map { it.jsonPrimitive.int }
                val actual = tok.encode(text).toList()
                if (expected != actual) failures.add("$lang '${text.replace("\n", "\\n")}': expected $expected got $actual")
                checked++
            }
        }
        println("checked $checked strings")
        failures.forEach { println("MISMATCH $it") }
        assertEquals("tokenizer mismatches", 0, failures.size)
    }
}
