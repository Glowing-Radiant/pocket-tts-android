package dev.pockettts.android

import android.speech.tts.TextToSpeech
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.pockettts.android.data.BundleStatus
import dev.pockettts.android.data.Catalog
import dev.pockettts.android.engine.NumberWords
import dev.pockettts.core.Audio
import dev.pockettts.core.AudioOps
import dev.pockettts.core.SynthesisParams
import dev.pockettts.core.Wav
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Android's number words in every language that needs them, and the Polish model. Needs a network. */
@RunWith(AndroidJUnit4::class)
class PolishAndNumbersTest {
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val app get() = inst.targetContext.applicationContext as PocketApp
    private val out get() = File(app.getExternalFilesDir(null), "polish").apply { mkdirs() }
    private fun log(s: String) { Log.i("PolishAndNumbersTest", s); File(out, "log.txt").appendText(s + "\n") }

    @Test
    fun a_numbersBecomeWords() {
        val text = "7:45, 10:05, 45%, 3,5, 21, 100, 2026, -5, 601234567, 05, $5, 24.12.2026"
        for (l in Catalog.bundles.filter { it.id != "indic" && it.locale.language != "en" }.map { it.locale }.distinct()) {
            val t0 = System.nanoTime()
            val said = NumberWords.of(l).apply(text) { false }
            log("$l (${(System.nanoTime() - t0) / 1_000_000} ms): $said")
            assertTrue("$l: $said", said.none { it.isDigit() || it in "%$\u00AD" })
        }
        assertEquals("Masz trzy nowe wiadomości, bateria czterdzieści pięć procent.", NumberWords.of(Locale("pl", "PL")).apply("Masz 3 nowe wiadomości, bateria 45%.") { false })
        assertEquals("Es ist sieben Uhr fünfundvierzig.", NumberWords.of(Locale.GERMANY).apply("Es ist 7:45.") { false })
    }

    @Test
    fun b_hindiReadsNumbers() {
        assumeTrue(app.models.isInstalled("hindi"))
        val engine = app.engines.engine("hindi")
        val plan = engine.planChunks("आपके फ़ोन में 3 नए संदेश हैं और बैटरी 45% है").joinToString(" ") { it.text }
        log("Hindi model gets: $plan")
        assertTrue(plan, plan.none { it.isDigit() })
        for (m in listOf("english_2026-10_wer_rl", "indic")) if (app.models.isInstalled(m))
            assertEquals(m, "You have 3 messages at 7:45.", app.engines.engine(m).planChunks("You have 3 messages at 7:45.").single().text)
    }

    @Test
    fun c_polishSpeaks() {
        val mine = app.models.isInstalled("polish")
        val before = app.models.installed().map { it.id }
        app.models.download("polish")
        try {
            val deadline = System.currentTimeMillis() + 5 * 60_000
            while (!app.models.isInstalled("polish") && System.currentTimeMillis() < deadline) {
                (app.models.status.value["polish"] as? BundleStatus.Failed)?.let { throw AssertionError(it.message) }
                Thread.sleep(500)
            }
            assertTrue(app.models.isInstalled("polish"))
            for ((n, text) in listOf(
                Catalog.sampleText("polish"), "Ustawienia", "Masz 3 nowe wiadomości, jest 7:45, a bateria ma 50%.",
                "Masz trzy nowe wiadomości, jest siedem czterdzieści pięć, a bateria ma pięćdziesiąt procent.",
            ).withIndex()) {
                app.engines.voice("polish", "b:lektorka")
                val parts = ArrayList<FloatArray>()
                app.engines.synthesize("polish", "b:lektorka", text, SynthesisParams(seed = 7), app.engines.newJob()) { parts.add(it) }
                Wav.write(File(out, "Polish ${n + 1}.wav"), Audio(AudioOps.concat(parts), 24000))
                val s = List(3) { app.engines.synthesize("polish", "b:lektorka", text, SynthesisParams(seed = 7, playbackRate = 4.8f), app.engines.newJob()) {} }.sortedBy { it.firstAudioMs }[1]
                log("Polish '${text.take(30)}': $s")
                assertTrue(s.audioSeconds > 0.4)
            }
            val ready = CountDownLatch(1)
            lateinit var tts: TextToSpeech
            inst.runOnMainSync { tts = TextToSpeech(inst.targetContext, { ready.countDown() }, inst.targetContext.packageName) }
            try {
                assertTrue(ready.await(30, TimeUnit.SECONDS))
                assertEquals(TextToSpeech.LANG_COUNTRY_AVAILABLE, tts.setLanguage(Locale("pl", "PL")))
                assertEquals("polish", app.systemVoices.find(tts.voice.name)!!.spec.id)
                assertTrue(tts.voices.any { it.name == "Lektorka, Polish" })
            } finally {
                tts.shutdown()
            }
        } finally {
            if (!mine) {
                app.engines.release("polish")
                app.models.delete("polish")
                for (v in Catalog.bundle("polish")!!.voices) app.voices.deleteBuiltin("polish", v.key)
            }
        }
        assertEquals(before, app.models.installed().map { it.id })
    }
}
