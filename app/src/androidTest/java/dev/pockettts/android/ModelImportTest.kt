package dev.pockettts.android

import android.app.UiAutomation
import android.content.Intent
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.util.Log
import android.view.accessibility.AccessibilityNodeInfo
import androidx.core.content.FileProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.pockettts.android.data.Catalog
import dev.pockettts.android.data.ModelFile
import dev.pockettts.android.data.ModelStore
import dev.pockettts.android.ui.MainActivity
import dev.pockettts.core.Audio
import dev.pockettts.core.AudioOps
import dev.pockettts.core.SynthesisParams
import dev.pockettts.core.Wav
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/**
 * Importing a model from a file. Needs `import/czech.zip` (btxev3's czech-vvolhejn folder with two of its
 * voices and a broken one) and `import/broken.zip` (the same with a damaged transformer) in the app's
 * external files folder.
 */
@RunWith(AndroidJUnit4::class)
class ModelImportTest {
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val app get() = inst.targetContext.applicationContext as PocketApp
    private val folder get() = File(app.getExternalFilesDir(null), "import")
    private fun file(name: String) = File(folder, name).also { assumeTrue("no $it", it.exists()) }
    private fun log(s: String) { Log.i("ModelImportTest", s); File(folder, "log.txt").appendText(s + "\n") }
    private fun staged() = app.storage.boot(ModelStore.IMPORTING).list().orEmpty().toList()
    private fun remove(id: String) { app.engines.release(id); app.models.delete(id) }

    @Test
    fun a_importSpeakDelete() {
        val zip = file("czech.zip")
        val before = app.models.installed().map { it.id }
        val t0 = System.nanoTime()
        val pending = app.modelImporter.open(zip.inputStream())
        log("read and tried in ${(System.nanoTime() - t0) / 1_000_000} ms: ${pending.name}, ${pending.languages}, ${pending.voiceCount} voices, bad ${pending.badVoices}, ${pending.bytes shr 20} MB")
        assertEquals("Czech Vvolhejn" to "Czech", pending.name to pending.languages)
        assertEquals(2 to listOf("broken"), pending.voiceCount to pending.badVoices)
        assertNull(app.modelImporter.languages("Klingonish"))
        val spec = app.modelImporter.finish(pending, pending.name, app.modelImporter.languages(pending.languages)!!)
        try {
            assertEquals(Locale("cs", "CZ"), spec.locale)
            assertEquals(6, spec.layers)
            assertEquals(emptyList<String>(), staged())
            assertEquals("b:alba", app.engines.resolveVoice(spec.id, null))
            for ((n, text) in listOf("Dobrý den, máte 3 nové zprávy a baterie má 45.", "Nastavení").withIndex()) for (v in listOf("b:alba", "b:anna")) {
                val parts = ArrayList<FloatArray>()
                app.engines.voice(spec.id, v)
                app.engines.synthesize(spec.id, v, text, SynthesisParams(seed = 7), app.engines.newJob()) { parts.add(it) }
                Wav.write(File(folder, "Czech ${n + 1}, ${v.removePrefix("b:")}.wav"), Audio(AudioOps.concat(parts), 24000))
                val s = List(3) { app.engines.synthesize(spec.id, v, text, SynthesisParams(seed = 7, playbackRate = 4.8f), app.engines.newJob()) {} }.sortedBy { it.firstAudioMs }[1]
                log("'$text' $v: $s")
                assertTrue(s.audioSeconds > 0.4)
            }
            assertTrue("numbers", app.engines.engine(spec.id).planChunks("Máte 3 zprávy.").single().text.none { it.isDigit() })

            // Android and screen readers get it like any other model.
            val ready = CountDownLatch(1)
            lateinit var tts: TextToSpeech
            inst.runOnMainSync { tts = TextToSpeech(inst.targetContext, { ready.countDown() }, inst.targetContext.packageName) }
            try {
                assertTrue(ready.await(30, TimeUnit.SECONDS))
                assertEquals(TextToSpeech.LANG_COUNTRY_AVAILABLE, tts.setLanguage(Locale("cs", "CZ")))
                assertTrue(tts.voices.map { it.name }.containsAll(listOf("Alba, Czech Vvolhejn", "Anna, Czech Vvolhejn")))
                val out = File(app.cacheDir, "czech-tts.wav")
                assertEquals(TextToSpeech.SUCCESS, tts.synthesizeToFile("Dobrý den.", Bundle(), out, "x"))
                val end = System.currentTimeMillis() + 20_000
                while ((tts.isSpeaking || out.length() < 10_000) && System.currentTimeMillis() < end) Thread.sleep(100)
                assertTrue("${out.length()} bytes", out.length() > 10_000)
                out.delete()
            } finally {
                tts.shutdown()
            }

            val again = assertThrows(ModelFile.InvalidFile::class.java) { app.modelImporter.open(zip.inputStream()) }
            log("again: ${again.message}")
            assertTrue("already have" in again.message!!)

            // The app starts again.
            assertTrue(ModelStore(app.storage, app.scope) { app.voices }.installed().any { it.id == spec.id })
        } finally {
            remove(spec.id)
        }
        assertEquals(before, app.models.installed().map { it.id })
        assertEquals(emptyList<String>(), staged())
        assertTrue(!app.storage.boot("voices/builtin/${spec.id}").exists() && !app.storage.boot("models/${spec.id}").exists())
    }

    @Test
    fun b_brokenModelIsRefused() {
        val before = app.models.installed().map { it.id }
        val e = assertThrows(ModelFile.InvalidFile::class.java) { app.modelImporter.open(file("broken.zip").inputStream()) }
        log("broken: ${e.message}")
        assertTrue("/" !in e.message!!)
        assertThrows(CancellationException::class.java) { app.modelImporter.open(file("czech.zip").inputStream()) { if (it > 20_000_000) throw CancellationException("stopped") } }
        assertEquals(emptyList<String>(), staged())
        assertEquals(before, app.models.installed().map { it.id })
    }

    /** Without voices in the file, it gets one from Kyutai's library. */
    @Test
    fun d_modelWithoutVoices() {
        val bare = File(app.cacheDir, "bare.zip")
        ZipInputStream(file("czech.zip").inputStream().buffered()).use { from ->
            ZipOutputStream(bare.outputStream().buffered()).use { to ->
                to.setLevel(0)
                generateSequence { from.nextEntry }.filter { "/voices/" !in it.name }.forEach { to.putNextEntry(ZipEntry(it.name)); from.copyTo(to); to.closeEntry() }
            }
        }
        val pending = try { app.modelImporter.open(bare.inputStream()) } finally { bare.delete() }
        assertEquals(0, pending.voiceCount)
        val spec = app.modelImporter.finish(pending, "", app.modelImporter.languages("cs, Slovak")!!)
        try {
            assertEquals("Imported model" to listOf("cs", "sk"), spec.title to spec.locales.map { it.language })
            runBlocking { app.voices.downloadBuiltin(spec.id, spec.defaultVoice) }
            assertEquals("b:alba_clip", app.engines.resolveVoice(spec.id, null))
            val s = app.engines.synthesize(spec.id, "b:alba_clip", "Dobrý den.", SynthesisParams(seed = 7), app.engines.newJob()) {}
            log("without voices: $s")
            assertTrue(s.audioSeconds > 0.4)
        } finally {
            remove(spec.id)
        }
    }

    @Test
    fun e_cancelWhileReading() = withDialog { ui ->
        assertNotNull(waitFor(ui, "Importing a model"))
        val end = System.currentTimeMillis() + 5_000
        while (staged().isEmpty() && System.currentTimeMillis() < end) Thread.sleep(50)
        assertTrue("not started", staged().isNotEmpty())
        click(ui, "Cancel")
        val gone = System.currentTimeMillis() + 5_000
        while (staged().isNotEmpty() && System.currentTimeMillis() < gone) Thread.sleep(50)
        assertEquals(emptyList<String>(), staged())
        assertNull(find(ui.rootInActiveWindow, "Importing a model"))
    }

    /** As a screen reader user does it, from a file another app hands over. */
    @Test
    fun c_dialog() = withDialog { ui ->
        assertNotNull(waitFor(ui, "Importing a model"))
        assertNotNull(waitFor(ui, "Import this model?", 60_000))
        ArrayList<String>().also { outline(ui.rootInActiveWindow, 0, it) }.forEach { log(it) }
        val language = editable(ui.rootInActiveWindow).last()
        fun type(s: String) = assertTrue(language.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, s) }))
        type("Klingonish")
        click(ui, "Import")
        assertNotNull(waitFor(ui, "This language is not known. Type its name, such as Czech, or its code, such as cs."))
        type("čeština")
        Thread.sleep(300)
        click(ui, "Import")
        assertNotNull(waitFor(ui, "Imported"))
        click(ui, "OK")
        click(ui, "Models")
        assertNotNull(waitFor(ui, "Import a model from a file"))
        assertNotNull(waitFor(ui, "Imported models"))
        assertNotNull(waitFor(ui, "Czech Vvolhejn"))
        assertTrue(Catalog.imported.isNotEmpty())
    }

    private fun withDialog(use: (UiAutomation) -> Unit) {
        val before = app.models.installed().map { it.id }.toSet()
        val shared = File(app.cacheDir, "exports/czech.zip")
        file("czech.zip").copyTo(shared.apply { parentFile!!.mkdirs() }, overwrite = true)
        val uri = FileProvider.getUriForFile(app, "${app.packageName}.files", shared)
        val ui = inst.getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)
        ui.executeShellCommand("input keyevent KEYCODE_WAKEUP").close() // asleep after the longer tests
        Thread.sleep(500)
        val activity = inst.startActivitySync(
            Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/octet-stream").setClass(app, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION),
        )
        inst.runOnMainSync { activity.setShowWhenLocked(true); activity.setTurnScreenOn(true) }
        try {
            use(ui)
        } finally {
            inst.runOnMainSync { activity.finish() }
            shared.delete()
            app.models.installed().filter { it.id !in before }.forEach { assertTrue(it.imported); remove(it.id) }
        }
        assertEquals(before, app.models.installed().map { it.id }.toSet())
        assertEquals(emptyList<String>(), staged())
        assertTrue(Catalog.imported.none { it.id !in before })
    }

    private fun editable(n: AccessibilityNodeInfo?): List<AccessibilityNodeInfo> =
        if (n == null) emptyList() else if (n.isEditable) listOf(n) else (0 until n.childCount).flatMap { editable(n.getChild(it)) }
}
