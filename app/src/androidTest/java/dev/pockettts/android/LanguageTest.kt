package dev.pockettts.android

import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.pockettts.android.data.BundleStatus
import dev.pockettts.android.data.Catalog
import dev.pockettts.core.Audio
import dev.pockettts.core.AudioOps
import dev.pockettts.core.SynthesisParams
import dev.pockettts.core.Wav
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Installs one model through the app (instrumentation argument `bundle`, default hindi), speaks
 * its sample text with the default voice, then through Android's TTS service in that language.
 */
@RunWith(AndroidJUnit4::class)
class LanguageTest {
    private val app get() = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as PocketApp
    private val out get() = File(app.getExternalFilesDir(null), "test-out").apply { mkdirs() }
    private fun log(s: String) { Log.i("LanguageTest", s); File(out, "language.txt").appendText(s + "\n") }

    @Test
    fun installAndSpeak() {
        val bundle = InstrumentationRegistry.getArguments().getString("bundle") ?: "hindi"
        val spec = Catalog.bundle(bundle)!!
        if (!app.models.isInstalled(bundle)) {
            app.models.download(bundle)
            val deadline = System.currentTimeMillis() + 25 * 60_000
            while (System.currentTimeMillis() < deadline) {
                val s = app.models.status.value[bundle]
                if (s == BundleStatus.Installed) break
                if (s is BundleStatus.Failed) throw AssertionError(s.message)
                Thread.sleep(1000)
            }
        }
        assertTrue(app.models.isInstalled(bundle))
        val voice = app.engines.resolveVoice(bundle, null)
        log("[$bundle] installed ${app.models.sizeOnDisk(bundle) / 1_048_576} MB, default voice $voice, voices ${app.voices.voicesFor(bundle).map { it.id }}")
        assertTrue("default voice missing", voice != null)

        val parts = ArrayList<FloatArray>()
        val t0 = System.nanoTime()
        // Own cancel token: a screen reader using the engine meanwhile must not cancel this check.
        val cv = app.engines.voice(bundle, voice!!)
        val stats = cv.engine.synthesize(Catalog.sampleText(bundle), cv, SynthesisParams(seed = 5), onAudio = { parts.add(it) })
        log("[$bundle] first call incl. load ${(System.nanoTime() - t0) / 1_000_000} ms: $stats")
        Wav.write(File(out, "lang_$bundle.wav"), Audio(AudioOps.concat(parts), 24000))
        assertTrue(stats.audioSeconds > 1.0)

        // Android TTS in this language.
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val ready = CountDownLatch(1)
        lateinit var tts: TextToSpeech
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            tts = TextToSpeech(ctx, { ready.countDown() }, ctx.packageName)
        }
        assertTrue(ready.await(30, TimeUnit.SECONDS))
        val avail = tts.isLanguageAvailable(spec.locale)
        val set = tts.setLanguage(spec.locale)
        log("[$bundle] isLanguageAvailable(${spec.locale})=$avail setLanguage=$set voice=${tts.voice?.name}")
        val done = CountDownLatch(1)
        var err: String? = null
        tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(id: String?) {}
            override fun onDone(id: String?) { done.countDown() }
            @Deprecated("Deprecated in Java") override fun onError(id: String?) { err = "error"; done.countDown() }
            override fun onError(id: String?, code: Int) { err = "error $code"; done.countDown() }
        })
        val f = File(out, "system_$bundle.wav")
        tts.setSpeechRate(1.0f) // the device default may be far faster (screen-reader users)
        tts.synthesizeToFile(Catalog.referenceText(bundle), null, f, "u")
        assertTrue(done.await(180, TimeUnit.SECONDS))
        log("[$bundle] system TTS err=$err bytes=${f.length()}")
        tts.shutdown()
        assertEquals(null, err)
        assertTrue(f.length() > 20_000)
    }
}
