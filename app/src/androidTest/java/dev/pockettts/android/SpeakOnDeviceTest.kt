package dev.pockettts.android

import android.app.UiAutomation
import android.content.Intent
import android.os.Bundle
import android.util.Log
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.pockettts.android.data.SpeakText
import dev.pockettts.android.data.SystemVoices
import dev.pockettts.android.ui.MainActivity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Goes through the Speak tab the way a screen reader does. Speaks aloud; puts the chosen voice back at the end. */
@RunWith(AndroidJUnit4::class)
class SpeakOnDeviceTest {
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val app get() = inst.targetContext.applicationContext as PocketApp

    @Test
    fun writeSpeakStopAndPlayAgain() {
        val installed = app.models.installed()
        assumeTrue("no model installed", installed.isNotEmpty())
        val before = app.prefs.playgroundBundle to app.prefs.playgroundVoice
        val ui = inst.getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)
        val activity = inst.startActivitySync(
            Intent(Intent.ACTION_MAIN).setClass(app, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK),
        )
        inst.runOnMainSync { activity.setShowWhenLocked(true); activity.setTurnScreenOn(true) }
        fun write(text: String) = assertTrue(waitForEditable(ui)!!.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        }))
        fun written() = waitForEditable(ui)!!.apply { refresh() }.text?.toString()
        fun look(name: String) {
            Thread.sleep(900)
            val lines = ArrayList<String>()
            outline(ui.rootInActiveWindow, 0, lines)
            lines.forEach { Log.i("SpeakOnDeviceTest", "$name| $it") }
        }
        try {
            assertNotNull(waitFor(ui, "Examples"))
            assertNull("audio buttons without audio", find(ui.rootInActiveWindow, "Save audio"))

            // Choose the last language's first voice.
            val spec = installed.last()
            click(ui, "Examples")
            assertNotNull(waitFor(ui, "Greeting"))
            look("examples")
            click(ui, "Greeting")
            Thread.sleep(500)
            click(ui, currentVoiceName())
            assertNotNull(waitFor(ui, "Choose a voice"))
            if (installed.size > 1) click(ui, SystemVoices.modelLabel(spec))
            Thread.sleep(500)
            look("picker")
            val pick = app.voices.voicesFor(spec.id).first { app.voices.exists(spec.id, it.id) }
            click(ui, pick.name)
            Thread.sleep(500)
            assertEquals(spec.id to pick.id, app.prefs.playgroundBundle to app.prefs.playgroundVoice)

            // Speak something short and hear it twice.
            write(SpeakText.examples(spec.id).first().text)
            look("ready")
            click(ui, "Clear")
            assertNotNull("not cleared", waitFor(ui, "Paste"))
            write(SpeakText.examples(spec.id).first().text)
            press(speakButton(ui))
            assertNotNull("not speaking", waitFor(ui, "Stop"))
            assertNotNull("no result", waitFor(ui, "Play again", 40_000))
            assertNotNull("never finished", speakButton(ui, 30_000))
            look("done")
            click(ui, "Play again")
            click(ui, "Stop")
            assertNotNull("did not stop", speakButton(ui))
            assertNotNull("lost the audio", find(ui.rootInActiveWindow, "Play again"))

            // Stopping halfway leaves the text alone and no half audio.
            press(speakButton(ui))
            click(ui, "Stop")
            assertNotNull(speakButton(ui))
            assertNull(find(ui.rootInActiveWindow, "Play again"))
            assertEquals(SpeakText.examples(spec.id).first().text, written())

            click(ui, "More settings")
            look("settings")
        } finally {
            inst.runOnMainSync { activity.finish() }
            app.prefs.playgroundBundle = before.first; app.prefs.playgroundVoice = before.second
        }
    }

    private fun currentVoiceName(): String {
        val spec = app.models.installed().let { all -> all.firstOrNull { it.id == app.prefs.playgroundBundle } ?: all.first() }
        val id = app.engines.resolveVoice(spec.id, app.prefs.playgroundVoice)
        return app.voices.voicesFor(spec.id).first { it.id == id }.name
    }

    /** The Speak button. The Speak tab says the same but cannot be pressed while it is open. */
    private fun speakButton(ui: UiAutomation, ms: Long = 10_000): AccessibilityNodeInfo? {
        fun search(n: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
            if (n == null) return null
            if (n.isClickable && n.isEnabled && find(n, "Speak") != null) return n
            for (i in 0 until n.childCount) search(n.getChild(i))?.let { return it }
            return null
        }
        val end = System.currentTimeMillis() + ms
        while (System.currentTimeMillis() < end) { search(ui.rootInActiveWindow)?.let { return it }; Thread.sleep(100) }
        return null
    }

    private fun press(n: AccessibilityNodeInfo?) = assertTrue(n!!.performAction(AccessibilityNodeInfo.ACTION_CLICK))
}
