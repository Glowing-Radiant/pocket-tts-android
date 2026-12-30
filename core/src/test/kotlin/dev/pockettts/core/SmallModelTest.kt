package dev.pockettts.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/** Kyutai's 18M model: a one-step sampler, a cache that grows as it fills, and narrower voice prints. */
class SmallModelTest {
    private val dir = System.getenv("POCKET_TTS_MODELS")?.takeIf { it.isNotEmpty() }?.let { File(it, "english_18m_refl_2026-10") }

    private fun withEngine(test: (PocketTtsEngine) -> Unit) {
        assumeTrue(dir?.isDirectory == true)
        PocketTtsEngine(dir!!).use(test)
    }

    private fun saved(name: String) = VoicePrompt.State.load(File(dir, "voices/$name.safetensors"))

    /** See [SplitCacheVoiceTest]: position 0 is the same for every voice, so it shows whether a saved one fits. */
    @Test
    fun savedVoicesFitThisModel() = withEngine { eng ->
        fun first(p: VoicePrompt) = eng.conditionVoice(p).use { eng.firstPosition(it) }
        val noise = java.util.Random(1).let { r -> FloatArray(48000) { r.nextGaussian().toFloat() * 0.05f } }
        val own = first(eng.encodeVoice(Audio(noise, 24000)))
        for (v in listOf("alba", "marius", "bill_boerst")) {
            val d = first(saved(v)).let { s -> assertEquals(16, s.size); own.indices.map { distance(own[it], s[it]) } }
            println("$v: ${d.map { "%.3f".format(it) }}")
            assertTrue("$v $d", d.all { it < 0.4 })
        }
    }

    @Test
    fun batchesDoNotCostQuality() = withEngine { eng ->
        eng.conditionVoice(saved("alba")).use { v ->
            fun run(max: Int) = eng.synthesizeToAudio(
                "The quick brown fox jumps over the lazy dog, and then it runs all the way back home again before the rain starts.",
                v, SynthesisParams(temperature = 0f, firstChunkFrames = max, maxChunkFrames = max),
            )
            val (one, s1) = run(1)
            val (big, s) = run(16)
            assertEquals(one.samples.size, big.samples.size)
            val d = distance(one.samples, big.samples)
            println("${s.frames} frames: relative difference ${"%.6f".format(d)}, ${"%.1f".format(s1.speedFactor)}x one by one, ${"%.1f".format(s.speedFactor)}x in batches")
            assertTrue("$d", d < 0.001)
        }
    }

    @Test
    fun voicesKeepTheirPitch() = withEngine { eng ->
        val text = "The quick brown fox jumps over the lazy dog. How are you doing today? I am glad to hear from you."
        fun speak(p: VoicePrompt) = eng.conditionVoice(p).use { List(3) { n -> eng.synthesizeToAudio(text, it, SynthesisParams(seed = 5L + n)).first } }
        val woman = speak(saved("alba"))
        val man = speak(saved("bill_boerst"))
        val (alba, albaClone, bill, billClone) = listOf(woman, speak(eng.encodeVoice(woman[0])), man, speak(eng.encodeVoice(man[0]))).map { pitch(it) }
        println("median pitch of Alba, her clone, Bill, his clone: ${listOf(alba, albaClone, bill, billClone).map { it.toInt() }} Hz")
        assertTrue(alba > bill)
        assertTrue(albaClone / alba in 0.85..1.15)
        assertTrue(billClone / bill in 0.85..1.15)
    }

    @Test
    fun replacesTheCharactersItsTrainingLacked() = withEngine { eng ->
        assertEquals(listOf("It's here, finally."), eng.planChunks("It\u2019s here\u2014 finally").map { it.text })
    }
}
