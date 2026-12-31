package dev.pockettts.android

import android.app.Activity
import android.app.UiAutomation
import android.content.Intent
import android.net.Uri
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Log
import android.view.accessibility.AccessibilityNodeInfo
import androidx.core.content.FileProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.pockettts.android.data.VoiceFile
import dev.pockettts.android.data.VoiceOrigin
import dev.pockettts.android.ui.MainActivity
import dev.pockettts.core.Audio
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.sin

/** Voice names in Android's own voice list, and opening a voice file from another app. */
@RunWith(AndroidJUnit4::class)
class VoicesOnDeviceTest {
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val app get() = inst.targetContext.applicationContext as PocketApp
    private fun log(s: String) { Log.i("VoicesOnDeviceTest", s) }

    @Test
    fun androidListsVoicesByTheirNames() {
        assumeTrue("no model installed", app.models.installed().isNotEmpty())
        val ready = CountDownLatch(1)
        lateinit var tts: TextToSpeech
        inst.runOnMainSync { tts = TextToSpeech(app, { ready.countDown() }, app.packageName) }
        assertTrue(ready.await(30, TimeUnit.SECONDS))
        try {
            val names = tts.voices.map { it.name }
            log("Android lists: ${names.sorted()}")
            assertEquals(names.size, names.toSet().size)
            for (m in app.voices.customMetas()) assertTrue("${m.name} is missing", names.any { it.startsWith(m.name) })
            assertTrue(names.none { it.startsWith("pocket-") })

            // The model chosen for its language, which need not be the first one.
            val first = app.models.installed().first()
            val chosen = app.prefs.bundleForLanguage(first.locale.language)
            val spec = app.models.installed().firstOrNull { it.id == chosen } ?: first
            val starred = app.systemVoices.nameOf(spec.id, app.engines.resolveVoice(spec.id, null)!!)
            tts.language = spec.locale
            assertEquals(starred, tts.voice.name)
            val other = tts.voices.first { it.locale == spec.locale && it.name != starred }
            assertEquals(TextToSpeech.SUCCESS, tts.setVoice(other))
            assertEquals(other.name, tts.voice.name)
            val done = CountDownLatch(1)
            var error: Int? = null
            tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(id: String?) {}
                override fun onDone(id: String?) = done.countDown()
                @Deprecated("Deprecated in Java") override fun onError(id: String?) { error = -1; done.countDown() }
                override fun onError(id: String?, code: Int) { error = code; done.countDown() }
            })
            val out = File(app.cacheDir, "named-voice.wav")
            tts.synthesizeToFile("This voice was chosen by its name.", null, out, "u")
            assertTrue(done.await(40, TimeUnit.SECONDS))
            assertEquals(null, error)
            log("${other.name} spoke ${out.length()} bytes")
            assertTrue(out.length() > 10_000)
            out.delete()
        } finally {
            tts.shutdown()
        }
    }

    @Test
    fun openingAVoiceFileImportsIt() {
        val name = "Import test voice"
        val clip = Audio(FloatArray(72_000) { (0.3 * sin(it * 0.05)).toFloat() }, 24_000)
        val id = app.voices.createCustom(name, VoiceOrigin.IMPORTED, "test", clip, true)
        val file = File(app.cacheDir, "exports/$name.${VoiceFile.EXTENSION}").apply { parentFile!!.mkdirs() }
        app.voices.export(listOf(id), file.outputStream())
        app.voices.deleteCustom(id)
        val before = app.voices.customMetas().map { it.id }.toSet()

        val uri: Uri = FileProvider.getUriForFile(app, "${app.packageName}.files", file)
        val open = Intent(Intent.ACTION_VIEW).setDataAndType(uri, VoiceFile.MIME).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        val handler = app.packageManager.queryIntentActivities(open, 0).firstOrNull { it.activityInfo.packageName == app.packageName }
        assertNotNull("Android does not offer Pocket TTS for voice files", handler)
        assertEquals(MainActivity::class.java.name, handler!!.activityInfo.name)

        // Keep the user's screen reader running: by default UiAutomation switches it off.
        val ui = inst.getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)
        var activity: Activity? = null
        try {
            activity = inst.startActivitySync(open.setClass(app, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)).also { a ->
                inst.runOnMainSync { a.setShowWhenLocked(true); a.setTurnScreenOn(true) }
            }
            assertNotNull("no import question", waitFor(ui, "Import $name?"))
            assertEquals(before, app.voices.customMetas().map { it.id }.toSet())
            var button = waitFor(ui, "Import")
            while (button != null && !button.isClickable) button = button.parent
            assertTrue(button!!.performAction(AccessibilityNodeInfo.ACTION_CLICK))
            assertNotNull("no confirmation", waitFor(ui, "$name is now in Your voices."))
            assertEquals(name, app.voices.customMeta(id)?.name)
            log("imported through the app")
        } finally {
            activity?.let { a -> inst.runOnMainSync { a.finish() } }
            app.voices.customMetas().filter { it.id !in before }.forEach { app.voices.deleteCustom(it.id) }
            file.delete()
        }
    }

    /** Walks through the Voices tab the way a screen reader does. Changes no voice and no setting. */
    @Test
    fun voicesTabFiltersSortsAndSearches() {
        val installed = app.models.installed()
        assumeTrue("no model installed", installed.isNotEmpty())
        val defaults = installed.associate { it.id to app.engines.resolveVoice(it.id, null) }
        val mine = app.voices.customVoices()
        val total = installed.sumOf { it.voices.size } + mine.size
        val ui = inst.getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)
        val activity = inst.startActivitySync(
            Intent(Intent.ACTION_MAIN).setClass(app, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK),
        )
        inst.runOnMainSync { activity.setShowWhenLocked(true); activity.setTurnScreenOn(true) }
        fun click(text: String) = click(ui, text)
        fun look(name: String) {
            Thread.sleep(900)
            val lines = ArrayList<String>()
            outline(ui.rootInActiveWindow, 0, lines)
            lines.forEach { log("$name| $it") }
        }
        fun count(n: Int) = if (n == 1) "1 voice" else "$n voices"
        try {
            click("Voices")
            assertNotNull("not every voice is listed", waitFor(ui, count(total)))
            look("all")
            val inUse = app.voices.voicesFor(installed.first().id).first { it.id == defaults[installed.first().id] }.name
            click("Play $inUse")
            click("Stop $inUse")
            assertNotNull("did not stop", waitFor(ui, "Play $inUse"))
            click("My voices")
            assertNotNull(waitFor(ui, count(mine.size)))
            look("mine")
            mine.firstOrNull()?.let { v ->
                click(v.name)
                assertNotNull("no sheet", waitFor(ui, "Export to a file"))
                look("sheet")
                ui.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK)
                Thread.sleep(700)
            }
            click("All")
            assertNotNull(waitFor(ui, count(total)))
            click("Sort: Recommended first")
            look("sortmenu")
            click("Language")
            assertNotNull(waitFor(ui, "Sort: Language"))
            look("bylanguage")
            click("Search voices")
            val field = waitForEditable(ui)!!
            field.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, android.os.Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, "alba")
            })
            val alba = installed.sumOf { s -> s.voices.count { it.label.lowercase().startsWith("alba") } }
            assertNotNull("search", waitFor(ui, count(alba)))
            look("search")
            click("New voice")
            assertNotNull(waitFor(ui, "Import a voice file"))
            look("new")
            assertEquals(defaults, installed.associate { it.id to app.engines.resolveVoice(it.id, null) })
        } finally {
            inst.runOnMainSync { activity.finish() }
        }
    }
}
