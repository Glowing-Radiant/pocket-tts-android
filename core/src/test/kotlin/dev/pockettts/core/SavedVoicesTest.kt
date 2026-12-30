package dev.pockettts.core

import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/**
 * Whether the saved voices of each language were made for the model we pair them with. Every voice
 * prompt starts with the same embedding, so position 0 of the cache depends on the model alone.
 */
class SavedVoicesTest {
    private val root = System.getenv("POCKET_TTS_MODELS")?.takeIf { it.isNotEmpty() }?.let(::File)

    private fun mismatch(dir: File, voice: File): Double = PocketTtsEngine(dir).use { eng ->
        val noise = java.util.Random(1).let { r -> FloatArray(48000) { r.nextGaussian().toFloat() * 0.05f } }
        fun first(p: VoicePrompt) = eng.conditionVoice(p).use { eng.firstPosition(it) }
        val own = first(eng.encodeVoice(Audio(noise, 24000)))
        val saved = first(VoicePrompt.State.load(voice))
        own.indices.map { distance(own[it], saved[it]).toDouble() }.sorted().let { it[it.size / 2] }
    }

    @Test
    fun voicesBelongToTheirModels() {
        assumeTrue(root?.isDirectory == true)
        var tested = 0
        for (lang in listOf("german", "german_24l", "french", "spanish", "italian", "portuguese")) {
            val dir = File(root, lang)
            val voice = File(dir, "voices").listFiles().orEmpty().minByOrNull { it.name } ?: continue
            val d = mismatch(dir, voice)
            println("$lang, ${voice.name}: ${"%.3f".format(d)}")
            assertTrue("$lang $d", d < 0.4)
            tested++
        }
        assumeTrue(tested > 0)
    }

    /** What 0.1 shipped, to show that the check above notices it. */
    @Test
    fun aprilModelsDoNotFitTheNewVoices() {
        val april = File(root, "april/german")
        assumeTrue(april.isDirectory)
        val d = mismatch(april, File(root, "german/voices/juergen.safetensors"))
        println("April's German with the new voices: ${"%.3f".format(d)}")
        assertTrue("$d", d > 0.9)
    }
}
