package dev.pockettts.android

import android.app.UiAutomation
import android.content.Intent
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Log
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.pockettts.android.data.VoiceOrigin
import dev.pockettts.android.ui.CreateMode
import dev.pockettts.android.ui.MainActivity
import dev.pockettts.android.ui.VoiceDraft
import dev.pockettts.android.ui.VoiceLab
import dev.pockettts.core.PocketTtsEngine
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

/** Blending and remixing while Android's text-to-speech talks through the same model, as TalkBack does. */
@RunWith(AndroidJUnit4::class)
class MadeVoicesOnDeviceTest {
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val app get() = inst.targetContext.applicationContext as PocketApp
    private val lab by lazy { VoiceLab(app) }
    private lateinit var tts: TextToSpeech
    private val spoken = AtomicInteger()
    private val failed = AtomicInteger()

    @Before
    fun connect() {
        val ready = CountDownLatch(1)
        inst.runOnMainSync { tts = TextToSpeech(app, { ready.countDown() }, app.packageName) }
        assertTrue(ready.await(30, TimeUnit.SECONDS))
        tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(id: String?) {}
            override fun onDone(id: String?) { spoken.incrementAndGet() }
            @Deprecated("Deprecated in Java") override fun onError(id: String?) { failed.incrementAndGet() }
        })
    }

    @After fun disconnect() = tts.shutdown()

    private fun whileAndroidSpeaks(bundle: String, make: (PocketTtsEngine.CancelToken) -> VoiceDraft) {
        tts.language = app.models.installed().first { it.id == bundle }.locale
        val talk = thread {
            for (text in listOf("Working on it.", "Cancel, button.")) {
                Thread.sleep(400)
                tts.speak(text, TextToSpeech.QUEUE_ADD, null, text)
            }
        }
        val draft = make(PocketTtsEngine.CancelToken())
        talk.join()
        Log.i("MadeVoicesOnDeviceTest", draft.summary)
        assertTrue("${draft.reference.durationSec} s", draft.reference.durationSec > 3)
        val deadline = System.currentTimeMillis() + 30_000
        while (spoken.get() < 2 && failed.get() == 0 && System.currentTimeMillis() < deadline) Thread.sleep(50)
        assertEquals("both announcements are spoken", 2 to 0, spoken.get() to failed.get())
    }

    private fun voices(): Pair<String, List<String>> {
        val spec = app.models.installed().firstOrNull { it.canClone && app.voices.voicesFor(it.id).size >= 2 }
        assumeTrue("needs a model with two voices", spec != null)
        return spec!!.id to app.voices.voicesFor(spec.id).map { it.id }
    }

    @Test
    fun blendSurvivesAScreenReader() {
        val (bundle, v) = voices()
        whileAndroidSpeaks(bundle) { lab.blend(bundle, v[0], v[1], 0.5f, 1234, it) }
    }

    @Test
    fun remixSurvivesAScreenReader() {
        val (bundle, v) = voices()
        whileAndroidSpeaks(bundle) { lab.remix(bundle, v[0], -3f, 0.7f, 1234, it) }
    }

    /** From the Voices tab to the saved voice, which is deleted again. */
    @Test
    fun aBlendIsShownAndSaved() {
        voices()
        val before = app.voices.customMetas().map { it.id }.toSet()
        fun made() = app.voices.customMetas().filter { it.id !in before && it.origin == VoiceOrigin.BLEND }
        val ui = inst.getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)
        ui.executeShellCommand("input keyevent KEYCODE_WAKEUP").close() // nothing is drawn while the screen is off
        val activity = inst.startActivitySync(
            Intent(Intent.ACTION_MAIN).setClass(app, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK),
        )
        inst.runOnMainSync { activity.setShowWhenLocked(true); activity.setTurnScreenOn(true) }
        try {
            click(ui, "Voices")
            click(ui, "New voice")
            click(ui, CreateMode.BLEND.blurb)
            assertNotNull(waitFor(ui, "Voice B"))
            press(ui, "Blend")
            assertNotNull("no finished voice", waitFor(ui, "New voice ready", 90_000))
            val lines = ArrayList<String>()
            outline(ui.rootInActiveWindow, 0, lines)
            assertTrue("$lines", lines.any { Regex("""\d+ frames from .+ s of audio · .+ 50% \+ .+ 50%""").containsMatchIn(it) })
            click(ui, "Save voice")
            assertNotNull("the dialog stays open", waitFor(ui, "New voice"))
            assertEquals(1, made().size)
        } finally {
            inst.runOnMainSync { activity.finish() }
            made().forEach { app.voices.deleteCustom(it.id) }
        }
    }

    /** Presses the button that says [text], where a heading says the same. */
    private fun press(ui: UiAutomation, text: String) {
        fun button(n: AccessibilityNodeInfo?, inside: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
            if (n == null) return null
            val target = if (n.isClickable) n else inside
            if (n.text?.toString() == text && target != null) return target
            for (i in 0 until n.childCount) button(n.getChild(i), target)?.let { return it }
            return null
        }
        val b = button(ui.rootInActiveWindow, null)
        assertNotNull("no button $text", b)
        assertTrue(b!!.performAction(AccessibilityNodeInfo.ACTION_CLICK))
    }
}
