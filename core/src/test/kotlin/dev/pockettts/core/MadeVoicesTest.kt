package dev.pockettts.core

import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/** Blending and remixing with a real model, step by step as the app's VoiceLab does it. */
class MadeVoicesTest {
    private val dir = System.getenv("POCKET_TTS_MODELS")?.takeIf { it.isNotEmpty() }?.let { File(it, "english_2026-10_wer_rl") }
    private val reference = "The quick brown fox jumps over the lazy dog. How are you doing today? I'm really glad to hear from you, it has been a while."
    private val text = "This is what the new voice sounds like. It should be easy to understand."

    private fun withEngine(test: (PocketTtsEngine) -> Unit) {
        assumeTrue(dir?.isDirectory == true)
        PocketTtsEngine(dir!!).use(test)
    }

    private fun saved(name: String) = VoicePrompt.load(File(dir, "voices/$name.safetensors"))
    private fun PocketTtsEngine.say(p: VoicePrompt, text: String, seed: Long, temperature: Float = 0.3f, cancel: PocketTtsEngine.CancelToken = PocketTtsEngine.CancelToken()) =
        conditionVoice(p).use { synthesizeToAudio(text, it, SynthesisParams(temperature = temperature, seed = seed, playbackRate = 0.1f), cancel).first }
    private fun PocketTtsEngine.pitchOf(p: VoicePrompt) = pitch(List(3) { say(p, text, 5L + it) })

    @Test
    fun aBlendLiesBetweenItsVoices() = withEngine { eng ->
        val (alba, jean) = listOf("alba", "jean").map { eng.encodeVoice(eng.say(saved(it), reference, 1234)) }
        val (high, mid, low) = listOf(alba, VoicePrompt.Embedding.blend(alba, jean, 0.5f), jean).map { eng.pitchOf(it) }
        println("Alba, half and half, Jean: ${listOf(high, mid, low).map { it.toInt() }} Hz")
        assertTrue(mid < high * 0.95 && mid > low * 1.05)
    }

    @Test
    fun aRemixIsShiftedAsAsked() = withEngine { eng ->
        val spoken = eng.say(saved("alba"), reference, 1234, temperature = 0.7f)
        val pitches = listOf(-4f, 0f, 4f).map { st -> eng.pitchOf(eng.encodeVoice(Audio(AudioOps.tapeShift(spoken.samples, 24000, st), 24000))) }
        println("4 semitones down, unshifted, 4 up: ${pitches.map { it.toInt() }} Hz")
        assertTrue(pitches[0] < pitches[1] * 0.9)
        assertTrue(pitches[2] > pitches[1] * 1.1)
    }

    /** A screen reader announces "Blending voices…" just after the button is pressed. */
    @Test
    fun speechDelaysMakingAVoiceButDoesNotEndIt() = withEngine { eng ->
        val passes = BackgroundPasses()
        val undisturbed = eng.say(saved("alba"), reference, 7)
        val announced = AtomicBoolean()
        var tries = 0
        val screenReader = thread {
            Thread.sleep(200)
            passes.whileSpeaking { announced.set(eng.say(saved("jean"), "Blending voices.", 1).samples.isNotEmpty()) }
        }
        val made = passes.run(PocketTtsEngine.CancelToken()) { pass -> tries++; eng.say(saved("alba"), reference, 7, cancel = pass) }
        screenReader.join()
        assertTrue(announced.get())
        println("tries: $tries")
        assertTrue("the announcement came too late to interrupt", tries > 1)
        assertTrue("the clip is cut short", made.samples.size == undisturbed.samples.size)
    }
}
