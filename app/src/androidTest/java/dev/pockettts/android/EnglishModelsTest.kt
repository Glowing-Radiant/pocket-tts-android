package dev.pockettts.android

import android.speech.tts.TextToSpeech
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.pockettts.android.data.BundleStatus
import dev.pockettts.android.data.VoiceOrigin
import dev.pockettts.core.Audio
import dev.pockettts.core.AudioOps
import dev.pockettts.core.SynthesisParams
import dev.pockettts.core.SynthesisStats
import dev.pockettts.core.Wav
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.FixMethodOrder
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.MethodSorters
import java.io.File
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.abs

/** Puts the English models side by side on the phone: speed, and audio files to listen to. */
@RunWith(AndroidJUnit4::class)
@FixMethodOrder(MethodSorters.NAME_ASCENDING)
class EnglishModelsTest {
    private val app get() = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as PocketApp
    private val april = "english_2026-04"
    private val december = "english_2026-10_wer_rl"
    private val small = "english_18m_refl_2026-10"
    private val out get() = File(app.getExternalFilesDir(null), "english").apply { mkdirs() }
    private fun log(s: String) { Log.i("EnglishModelsTest", s); File(out, "log.txt").appendText(s + "\n") }

    @Test
    fun a_download() {
        for (m in listOf(december, small)) {
            app.models.download(m)
            val deadline = System.currentTimeMillis() + 10 * 60_000
            while (!app.models.isInstalled(m) && System.currentTimeMillis() < deadline) {
                (app.models.status.value[m] as? BundleStatus.Failed)?.let { throw AssertionError(it.message) }
                Thread.sleep(500)
            }
            assertTrue(m, app.models.isInstalled(m))
            assertTrue(m, app.voices.hasBuiltin(m, "alba"))
        }
        val names = app.systemVoices.list().map { it.name }
        assertTrue(names.containsAll(listOf("Alba, English December", "Alba, English small")))
        assertEquals(names.size, names.toSet().size)
    }

    /** What an app gets that asks for English, or for a voice it saved before December existed. */
    @Test
    fun b_defaultAndSavedVoices() {
        assumeTrue(app.models.isInstalled(april) && app.models.isInstalled(december))
        val choice = app.prefs.bundleForLanguage("en")
        val expected = if (choice != null && app.models.isInstalled(choice)) choice else december
        log("chosen English model: $choice, chosen voice: ${app.engines.chosenVoice(expected)?.take(2)}")
        val ready = CountDownLatch(1)
        lateinit var tts: TextToSpeech
        val i = InstrumentationRegistry.getInstrumentation()
        i.runOnMainSync { tts = TextToSpeech(i.targetContext, { ready.countDown() }, i.targetContext.packageName) }
        try {
            assertTrue(ready.await(30, TimeUnit.SECONDS))
            tts.language = Locale.US
            val used = app.systemVoices.find(tts.voice.name)!!
            assertEquals(expected, used.spec.id)
            assertEquals("the voice chosen for one English model holds for all", app.engines.resolveVoice(expected, null), used.voiceId)
            val saved = tts.voices.single { it.name == "Alba, English" }
            assertEquals(TextToSpeech.SUCCESS, tts.setVoice(saved))
            assertEquals(april, app.systemVoices.find(tts.voice.name)!!.spec.id)
        } finally {
            tts.shutdown()
        }
    }

    /** Your own voices work on every English model. */
    @Test
    fun c_cloneOnEveryModel() {
        val source = ArrayList<FloatArray>()
        app.engines.synthesize(april, "b:alba", "The quick brown fox jumps over the lazy dog. How are you doing today?", SynthesisParams(seed = 5), app.engines.newJob()) { source.add(it) }
        val id = app.voices.createCustom("Test clone", VoiceOrigin.LIBRARY, "test", app.voices.prepareReference(Audio(AudioOps.concat(source), 24000)), true)
        try {
            for (m in listOf(december, small)) {
                val parts = ArrayList<FloatArray>()
                val t = System.nanoTime(); app.engines.voice(m, "c:$id")
                log("$m: own voice ready in ${(System.nanoTime() - t) / 1_000_000} ms")
                app.engines.synthesize(m, "c:$id", "This voice was cloned on the phone.", SynthesisParams(seed = 3), app.engines.newJob()) { parts.add(it) }
                val sound = AudioOps.concat(parts)
                assertTrue(m, sound.size in 24_000..240_000 && sound.maxOf { abs(it) } > 0.05f)
            }
        } finally {
            app.engines.forgetVoice("c:$id"); app.voices.deleteCustom(id)
        }
    }

    @Test
    fun d_compare() {
        val models = listOf(april, december, small)
        assumeTrue(models.all { app.models.isInstalled(it) })
        val texts = listOf(
            "Settings.",
            "Messages, 3 new, double tap to activate.",
            "The meeting on 14 March 2027 moved to 4:30 PM, room 208. Dr. Nguyen will bring the Wi-Fi password, the USB cable and 12 printed copies.",
        )
        val runs = HashMap<Pair<String, String>, ArrayList<SynthesisStats>>()
        for (m in models) {
            app.engines.release()
            val t = System.nanoTime(); app.engines.engine(m)
            val t1 = System.nanoTime(); app.engines.voice(m, "b:alba")
            log("$m: load ${(t1 - t) / 1_000_000} ms, voice ${(System.nanoTime() - t1) / 1_000_000} ms")
            app.engines.synthesize(m, "b:alba", "Warm up.", SynthesisParams(seed = 1), app.engines.newJob()) {}
            repeat(4) { round ->
                for ((i, text) in texts.withIndex()) {
                    val parts = ArrayList<FloatArray>()
                    val s = app.engines.synthesize(m, "b:alba", text, SynthesisParams(seed = 7L + round, playbackRate = 4.8f), app.engines.newJob()) { parts.add(it) }
                    runs.getOrPut(m to text) { ArrayList() }.add(s)
                    if (round == 0) Wav.write(File(out, "${m}_${i + 1}.wav"), Audio(AudioOps.concat(parts), 24000))
                }
            }
        }
        for (text in texts) for (m in models) {
            val r = runs.getValue(m to text)
            fun med(f: (SynthesisStats) -> Double) = "%.1f".format(r.map(f).sorted()[r.size / 2])
            log("$m '${text.take(12)}': first audio ${med { it.firstAudioMs.toDouble() }} ms, ${med { it.speedFactor }}x real time, ${med { it.audioSeconds }} s, " +
                "per frame: text model ${med { it.lmMs.toDouble() / it.frames }} ms, decoder ${med { it.decodeMs.toDouble() / it.frames }} ms")
            assertTrue("$m: ${r.map { it.audioSeconds }}", r.all { it.audioSeconds in 0.4..20.0 })
        }
    }
}
