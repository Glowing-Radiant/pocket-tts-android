package dev.pockettts.core

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Models from PocketTTS.cpp's exporter keep each layer's keys and values apart, in half precision,
 * while Kyutai's saved voices hold them in one tensor.
 */
class SplitCacheVoiceTest {
    @Test
    fun halfPrecisionRounds() {
        val expected = mapOf(
            0f to 0x0000, 1f to 0x3C00, -2f to 0xC000, 65504f to 0x7BFF, 65520f to 0x7C00, 0.1f to 0x2E66,
            1f + 1f / 2048 to 0x3C00, 1f + 3f / 2048 to 0x3C02, 5.9604645e-8f to 0x0001, 6.1035156e-5f to 0x0400, 1e-9f to 0,
            Float.NEGATIVE_INFINITY to 0xFC00,
        )
        for ((f, h) in expected) assertEquals("$f", h, floatToHalf(f).toInt() and 0xffff)
    }

    private val original = System.getenv("POCKET_TTS_MODELS")?.takeIf { it.isNotEmpty() }?.let { File(it, "english_2026-10_wer_rl") }
    /** A copy: the engine shortens the cache declared in the model file itself. */
    private val dir = File("build/test-out/split-cache")

    @Before
    fun copyModel() {
        dir.deleteRecursively()
        original?.takeIf { it.isDirectory }?.copyRecursively(dir) ?: return
        OnnxShapePatcher.patchFile(File(dir, "flow_lm_main_int8.onnx"), 512, 1000) // another test may have shortened it
    }

    @After
    fun deleteCopy() { dir.deleteRecursively() }

    /**
     * Every voice prompt starts with the same marker, and the transformer is causal. So position 0
     * of Kyutai's saved voice must match what the graph itself computes for any other prompt.
     */
    @Test
    fun savedVoiceLandsWhereTheGraphKeepsIt() {
        assumeTrue(dir.isDirectory)
        PocketTtsEngine(dir).use { eng ->
            fun first(p: VoicePrompt) = eng.conditionVoice(p).use { eng.firstPosition(it) }
            fun noise(seed: Long, sec: Int) = java.util.Random(seed).let { r -> first(eng.encodeVoice(Audio(FloatArray(24000 * sec) { r.nextGaussian().toFloat() * 0.05f }, 24000))) }
            val a = noise(1, 2)
            for (v in listOf("alba", "marius", "bill_boerst")) {
                val b = first(VoicePrompt.State.load(File(dir, "voices/$v.safetensors")))
                assertEquals(12, b.size)
                // The int8 graph differs from itself by up to 0.19 between prompts; anything misplaced by over 1.
                for (k in a.indices) {
                    assertTrue("$v, tensor $k", distance(a[k], b[k]) < 0.4)
                    for (shift in 1..2) assertTrue("$v, tensor $k moved by $shift", distance(a[k], b[(k + shift) % 12]) > 0.9)
                }
            }
        }
    }

    /** Saved voices sound like themselves, and cloning one from its own speech lands near it. */
    @Test
    fun voicesKeepTheirPitch() {
        assumeTrue(dir.isDirectory)
        val text = "The quick brown fox jumps over the lazy dog. How are you doing today? I am glad to hear from you."
        PocketTtsEngine(dir).use { eng ->
            fun speak(p: VoicePrompt) = eng.conditionVoice(p).use { List(3) { n -> eng.synthesizeToAudio(text, it, SynthesisParams(seed = 5L + n)).first } }
            val woman = speak(VoicePrompt.State.load(File(dir, "voices/alba.safetensors")))
            val man = speak(VoicePrompt.State.load(File(dir, "voices/bill_boerst.safetensors")))
            val pitches = listOf(woman, speak(eng.encodeVoice(woman[0])), man, speak(eng.encodeVoice(man[0]))).map { pitch(it) }
            println("median pitch of Alba, her clone, Bill, his clone: ${pitches.map { it.toInt() }} Hz")
            val (alba, albaClone, bill, billClone) = pitches
            assertTrue(alba > bill)
            assertTrue(albaClone / alba in 0.85..1.15)
            assertTrue(billClone / bill in 0.85..1.15)
        }
    }

    @Test
    fun aShorterCacheChangesNothing() {
        assumeTrue(dir.isDirectory)
        fun speak(positions: Int) = PocketTtsEngine(dir, EngineOptions(kvCacheLength = positions)).use { eng ->
            eng.conditionVoice(VoicePrompt.State.load(File(dir, "voices/alba.safetensors"))).use { v ->
                val lat = ArrayList<FloatArray>()
                eng.synthesize("Hello world, this is a test.", v, SynthesisParams(temperature = 0f), onLatent = { lat.add(it) }, onAudio = {})
                eng.kvCacheLength to AudioOps.concat(lat)
            }
        }
        val (full, a) = speak(0)
        val (short, b) = speak(512)
        assertEquals(1000, full); assertEquals(512, short)
        assertEquals(a.size, b.size)
        assertTrue(a.indices.all { abs(a[it] - b[it]) < 1e-5f })
    }

    /** Its decoder remembers 250 steps and a frame takes 16, so big batches would overwrite what they still need. */
    @Test
    fun batchesDoNotCostQuality() {
        assumeTrue(dir.isDirectory)
        PocketTtsEngine(dir).use { eng ->
            eng.conditionVoice(VoicePrompt.State.load(File(dir, "voices/alba.safetensors"))).use { v ->
                fun compare(text: String): Double {
                    val p = SynthesisParams(temperature = 0f)
                    val (one, s1) = eng.synthesizeToAudio(text, v, p.copy(firstChunkFrames = 1, maxChunkFrames = 1))
                    val (big, s) = eng.synthesizeToAudio(text, v, p.copy(firstChunkFrames = 16))
                    assertEquals(one.samples.size, big.samples.size)
                    return distance(one.samples, big.samples).also {
                        println("${s.frames} frames: relative difference ${"%.5f".format(it)}, decoding ${s1.decodeMs} ms one by one, ${s.decodeMs} ms in batches")
                    }
                }
                assertTrue(compare("Settings.") < 0.001)
                assertTrue(compare("The quick brown fox jumps over the lazy dog, and then it runs all the way back home again before the rain starts.") < 0.1)
            }
        }
    }
}
