package dev.pockettts.android

import android.speech.tts.TextToSpeech
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.pockettts.android.data.BundleStatus
import dev.pockettts.android.data.Catalog
import dev.pockettts.android.data.Downloader
import dev.pockettts.android.data.HfSource
import dev.pockettts.android.data.ModelStore
import dev.pockettts.android.data.VoiceOrigin
import dev.pockettts.core.Audio
import dev.pockettts.core.AudioOps
import dev.pockettts.core.SynthesisParams
import dev.pockettts.core.SynthesisStats
import dev.pockettts.core.Wav
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeFalse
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

/** Updating a model that 0.1 installed, and the model for several Indian languages. Needs a network. */
@RunWith(AndroidJUnit4::class)
@FixMethodOrder(MethodSorters.NAME_ASCENDING)
class LanguageModelsTest {
    private val app get() = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as PocketApp
    private val out get() = File(app.getExternalFilesDir(null), "languages").apply { mkdirs() }
    private fun log(s: String) { Log.i("LanguageModelsTest", s); File(out, "log.txt").appendText(s + "\n") }

    private fun speak(model: String, voice: String, text: String, rate: Float = 1f, file: String? = null, atLeast: Double = 0.5): SynthesisStats {
        val parts = ArrayList<FloatArray>()
        val s = app.engines.synthesize(model, voice, text, SynthesisParams(seed = 7, playbackRate = rate), app.engines.newJob()) { parts.add(it) }
        val sound = AudioOps.concat(parts)
        assertTrue("$model $voice: ${sound.size} samples", sound.size >= atLeast * 24_000 && sound.maxOf { abs(it) } > 0.05f)
        file?.let { Wav.write(File(out, it), Audio(sound, 24000)) }
        return s
    }

    @Test
    fun a_updateGerman() {
        assumeFalse("German is the user's own", app.models.isInstalled("german"))
        assumeTrue(app.models.isInstalled("english_2026-10_wer_rl"))
        val old = HfSource("KevinAHM/pocket-tts-onnx", "58a6d00cf13d239b6748cb0769f35c580a8f606c", "onnx/german/")
        val dir = app.storage.boot("models/german")
        var clone: String? = null
        try {
            runBlocking {
                listOf("bundle.json", "tokenizer.model", "bos_before_voice.npy", "flow_lm_main_int8.onnx", "flow_lm_flow.onnx", "mimi_decoder.onnx", "text_conditioner.onnx", "mimi_encoder.onnx")
                    .map { f -> async(Dispatchers.IO) { Downloader.download(old.url(f), File(dir, f)) {} } }.awaitAll()
                app.voices.downloadBuiltin("german", "juergen")
            }
            File(dir, ".complete").writeText("${System.currentTimeMillis()}") // as 0.1 wrote it
            app.models.refresh()
            assertEquals(BundleStatus.NotInstalled, app.models.updates.value["german"])
            val text = "Guten Morgen! Du hast drei neue Nachrichten, und das Treffen beginnt um zehn Uhr."
            // The voices 0.1 paired with this model do not fit it, so speech breaks off almost at once.
            log("German before the update: ${speak("german", "b:juergen", text, file = "German before.wav", atLeast = 0.0)}")
            val source = ArrayList<FloatArray>()
            app.engines.synthesize("english_2026-10_wer_rl", "b:alba", "The quick brown fox jumps over the lazy dog. How are you doing today?", SynthesisParams(seed = 5), app.engines.newJob()) { source.add(it) }
            clone = app.voices.createCustom("Test clone", VoiceOrigin.LIBRARY, "test", app.voices.prepareReference(Audio(AudioOps.concat(source), 24000)), true)
            speak("german", "c:$clone", text)

            app.models.update("german")
            var spoken = 0
            val deadline = System.currentTimeMillis() + 5 * 60_000
            while ("german" in app.models.updates.value && System.currentTimeMillis() < deadline) {
                (app.models.updates.value["german"] as? BundleStatus.Failed)?.let { throw AssertionError(it.message) }
                assertTrue("still installed", app.models.isInstalled("german"))
                speak("german", "b:juergen", "Einen Moment bitte.", atLeast = 0.0); spoken++
                Thread.sleep(300)
            }
            assertFalse("german" in app.models.updates.value)
            log("the old German spoke $spoken times during the update")
            assertEquals(2, ModelStore.installedVersion(app.storage, "german"))
            assertFalse(app.storage.boot("updates/german").exists())
            log("German after the update: ${speak("german", "b:juergen", text, file = "German after.wav", atLeast = 3.0)}")
            speak("german", "c:$clone", text)
            val prints = app.storage.private("voices/custom/$clone").list().orEmpty().filter { it.startsWith("emb_german") }.toSet()
            assertEquals(setOf("emb_german.safetensors", "emb_german-v2.safetensors"), prints)
            assertEquals("Jürgen, German", app.systemVoices.nameOf("german", "b:juergen"))
        } finally {
            clone?.let { app.engines.forgetVoice("c:$it"); app.voices.deleteCustom(it) }
            app.engines.release("german")
            app.models.delete("german")
            app.voices.deleteBuiltin("german", "juergen")
        }
    }

    @Test
    fun b_indianModel() {
        val before = app.models.installed().filter { it.id != "indic" }.map { it.id }
        app.models.download("indic")
        val deadline = System.currentTimeMillis() + 5 * 60_000
        while (!app.models.isInstalled("indic") && System.currentTimeMillis() < deadline) {
            (app.models.status.value["indic"] as? BundleStatus.Failed)?.let { throw AssertionError(it.message) }
            Thread.sleep(500)
        }
        assertTrue(app.models.isInstalled("indic"))
        runBlocking { app.voices.downloadBuiltin("indic", "alba_clip"); app.voices.downloadBuiltin("indic", "syspin") }
        for (l in Catalog.bundle("indic")!!.locales) {
            val s = speak("indic", "b:geetha", Catalog.sampleTextIn(l.language), file = "Indian model, ${l.getDisplayLanguage(Locale.ENGLISH)}.wav")
            log("$l: $s")
        }

        val ready = CountDownLatch(1)
        lateinit var tts: TextToSpeech
        val i = InstrumentationRegistry.getInstrumentation()
        i.runOnMainSync { tts = TextToSpeech(i.targetContext, { ready.countDown() }, i.targetContext.packageName) }
        try {
            assertTrue(ready.await(30, TimeUnit.SECONDS))
            for ((language, own) in listOf("hi" to "hindi", "ta" to "tamil", "mr" to null, "kn" to null)) {
                assertTrue(language, tts.setLanguage(Locale(language, "IN")) >= TextToSpeech.LANG_AVAILABLE)
                val used = app.systemVoices.find(tts.voice.name)!!
                assertEquals(language, used.locale.language)
                val expected = app.prefs.bundleForLanguage(language) ?: own?.takeIf { it in before } ?: "indic"
                assertEquals("model for $language", expected, used.spec.id)
                log("$language is spoken by ${used.spec.id}")
            }
            assertEquals(tts.voices.size, tts.voices.map { it.name }.toSet().size)
        } finally {
            tts.shutdown()
        }
    }

    @Test
    fun c_compareWithTheModelsOfOneLanguage() {
        assumeTrue(app.models.isInstalled("indic"))
        val texts = mapOf(
            "Hindi" to listOf("सेटिंग्स", "आज मौसम बहुत सुहावना है और बाज़ार में काफ़ी भीड़ है, आप कैसे हैं?", "आपके phone में तीन नए messages हैं, और battery 45 percent है।"),
            "Tamil" to listOf("அமைப்புகள்", "இன்று வானிலை மிகவும் இனிமையாக இருக்கிறது. நீங்கள் எப்படி இருக்கிறீர்கள்?"),
        )
        for ((language, own, voice) in listOf(Triple("Hindi", "hindi", "b:alba_clip"), Triple("Tamil", "tamil", "b:geetha"))) {
            if (!app.models.isInstalled(own) || !app.voices.exists(own, voice)) { log("$language: own model or voice missing"); continue }
            for (m in listOf(own, "indic")) {
                app.engines.voice(m, voice)
                speak(m, voice, texts.getValue(language).last(), rate = 4.8f)
                for ((n, text) in texts.getValue(language).withIndex()) {
                    speak(m, voice, text, file = "$language ${n + 1}, ${if (m == own) "current" else "new"} model.wav")
                    val s = List(3) { speak(m, voice, text, rate = 4.8f) }.sortedBy { it.firstAudioMs }[1]
                    log("$language ${n + 1} $m: $s")
                }
            }
        }
    }
}
