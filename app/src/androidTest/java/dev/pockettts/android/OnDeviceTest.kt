package dev.pockettts.android

import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.pockettts.android.data.BundleStatus
import dev.pockettts.android.data.Catalog
import dev.pockettts.android.data.Downloader
import dev.pockettts.core.Audio
import dev.pockettts.core.AudioOps
import dev.pockettts.core.SynthesisParams
import dev.pockettts.core.Wav
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.FixMethodOrder
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.MethodSorters
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** End-to-end checks on a real phone: download, speed, cloning, and the system TTS service. */
@RunWith(AndroidJUnit4::class)
@FixMethodOrder(MethodSorters.NAME_ASCENDING)
class OnDeviceTest {
    private val app get() = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as PocketApp
    private val bundle = "english_2026-04"
    private val out get() = File(app.getExternalFilesDir(null), "test-out").apply { mkdirs() }
    private fun log(s: String) { Log.i("OnDeviceTest", s); println(s) }

    @Test
    fun a_downloadModel() {
        if (!app.models.isInstalled(bundle)) {
            app.models.download(bundle)
            val deadline = System.currentTimeMillis() + 20 * 60_000
            while (System.currentTimeMillis() < deadline) {
                val s = app.models.status.value[bundle]
                if (s == BundleStatus.Installed) break
                if (s is BundleStatus.Failed) throw AssertionError(s.message)
                Thread.sleep(1000)
            }
        }
        assertTrue(app.models.isInstalled(bundle))
        assertTrue(app.voices.hasBuiltin(bundle, "alba"))
        log("model size on disk: ${app.models.sizeOnDisk(bundle) / 1_048_576} MB")
    }

    @Test
    fun b_speedAndLatency() {
        val t0 = System.nanoTime()
        val eng = app.engines.engine(bundle)
        log("engine load ${(System.nanoTime() - t0) / 1_000_000} ms (sessions ${eng.loadMs} ms)")
        val t1 = System.nanoTime()
        app.engines.voice(bundle, "b:alba")
        log("voice condition ${(System.nanoTime() - t1) / 1_000_000} ms")
        for (text in listOf("Button.", "Settings, double tap to activate.",
            "Pocket TTS now runs on Android. It streams audio while it is still thinking, so a screen reader can start talking almost immediately.")) {
            val parts = ArrayList<FloatArray>()
            val stats = app.engines.synthesize(bundle, "b:alba", text, SynthesisParams(seed = 7), app.engines.newJob()) { parts.add(it) }
            log("'${text.take(30)}' -> $stats speed=${"%.2f".format(stats.speedFactor)}x")
            Wav.write(File(out, "speed_${text.length}.wav"), Audio(AudioOps.concat(parts), 24000))
        }
    }

    @Test
    fun c_cloneVoice() {
        val f = File(app.cacheDir, "casual.wav")
        runBlocking { Downloader.download(Catalog.clipUrl("alba-mackenna/casual.wav"), f) {} }
        val eng = app.engines.engine(bundle)
        val ref = app.voices.prepareReference(Wav.read(f))
        val t0 = System.nanoTime()
        val emb = eng.encodeVoice(ref)
        log("encode ${ref.durationSec}s -> ${emb.frames} frames in ${(System.nanoTime() - t0) / 1_000_000} ms")
        val id = app.voices.createCustom("Test clone", dev.pockettts.android.data.VoiceOrigin.LIBRARY, "test", ref, true, bundle, emb)
        val parts = ArrayList<FloatArray>()
        val stats = app.engines.synthesize(bundle, "c:$id", "This voice was cloned on the phone from a ten second clip.", SynthesisParams(seed = 3), app.engines.newJob()) { parts.add(it) }
        log("cloned voice: $stats")
        Wav.write(File(out, "cloned.wav"), Audio(AudioOps.concat(parts), 24000))
        app.engines.forgetVoice("c:$id"); app.voices.deleteCustom(id)
    }

    @Test
    fun d_systemTtsService() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val ready = CountDownLatch(1)
        var status = -99
        lateinit var tts: TextToSpeech
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            tts = TextToSpeech(ctx, { s -> status = s; ready.countDown() }, ctx.packageName)
        }
        assertTrue(ready.await(30, TimeUnit.SECONDS))
        assertEquals(TextToSpeech.SUCCESS, status)
        log("engine voices: ${tts.voices?.map { it.name }?.take(5)}; default=${tts.defaultVoice?.name}")
        log("isLanguageAvailable(en-US)=${tts.isLanguageAvailable(java.util.Locale.US)} fr=${tts.isLanguageAvailable(java.util.Locale.FRANCE)}")
        val done = CountDownLatch(1)
        var err: String? = null
        tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(id: String?) {}
            override fun onDone(id: String?) { done.countDown() }
            @Deprecated("Deprecated in Java") override fun onError(id: String?) { err = "error"; done.countDown() }
            override fun onError(id: String?, code: Int) { err = "error $code"; done.countDown() }
        })
        val file = File(out, "system_tts.wav")
        tts.setSpeechRate(2.0f)
        val t0 = System.nanoTime()
        tts.synthesizeToFile("Hello from the Android text to speech service. This sentence was spoken at double speed.", null, file, "u1")
        assertTrue(done.await(120, TimeUnit.SECONDS))
        log("system TTS synthesizeToFile in ${(System.nanoTime() - t0) / 1_000_000} ms, err=$err, bytes=${file.length()}")
        tts.shutdown()
        assertEquals(null, err)
        assertTrue(file.length() > 10_000)
    }
}
