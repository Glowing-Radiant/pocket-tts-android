package dev.pockettts.android

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.pockettts.android.data.AppStorage
import dev.pockettts.android.data.ModelStore
import dev.pockettts.android.data.Prefs
import dev.pockettts.android.data.VoiceStore
import dev.pockettts.android.engine.EngineManager
import dev.pockettts.core.SynthesisParams
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Speech before the first unlock, simulated: private storage throws when anything touches it. */
@RunWith(AndroidJUnit4::class)
class BootStorageTest {
    private val ctx get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val app get() = ctx.applicationContext as PocketApp
    private fun log(s: String) { Log.i("BootStorageTest", s) }

    @Test
    fun speaksWithInstalledModelsWhileLocked() {
        assumeTrue("no model installed", app.models.installed().isNotEmpty())
        val bootRoot = ctx.createDeviceProtectedStorageContext().filesDir
        // The app moves files and voice prints in the background after an update.
        val expected = app.models.installed().map { it.id }
        val deadline = System.currentTimeMillis() + 50_000
        fun ready() = expected.all { id ->
            val v = app.engines.resolveVoice(id, null)
            File(bootRoot, "models/$id/.complete").exists() && (v == null || !v.startsWith("c:") ||
                File(bootRoot, "voices/boot-custom/$id/${v.removePrefix("c:")}.safetensors").exists())
        }
        while (!ready() && System.currentTimeMillis() < deadline) Thread.sleep(200)

        val locked = AppStorage(bootRoot, { throw AssertionError("private storage touched while locked") }, { false })
        val voices = VoiceStore(ctx, locked)
        val models = ModelStore(locked, app.scope) { voices }
        val engines = EngineManager(models, voices, Prefs(ctx))
        assertEquals(expected, models.installed().map { it.id })
        try {
            for (id in expected) {
                val voice = engines.resolveVoice(id, null)
                assertEquals("default voice of $id", app.engines.resolveVoice(id, null), voice)
                var samples = 0
                val t0 = System.nanoTime()
                val stats = engines.synthesize(id, voice!!, dev.pockettts.android.data.Catalog.sampleText(id), SynthesisParams(seed = 5), engines.newJob()) { samples += it.size }
                log("[$id] $voice spoke ${samples / 24000.0} s, incl. load ${(System.nanoTime() - t0) / 1_000_000} ms: $stats")
                assertTrue(samples > 24_000)
                engines.release(id)
            }
        } finally {
            engines.release()
        }
    }

    @Test
    fun bootStorageHoldsOnlyTheDefaultCustomVoicePrint() {
        val root = File(ctx.cacheDir, "boot-test").apply { deleteRecursively(); mkdirs() }
        try {
            var unlocked = true
            val storage = AppStorage(File(root, "boot"), { File(root, "private") }, { unlocked })
            val voices = VoiceStore(ctx, storage)
            for (id in listOf("one", "two")) File(root, "private/voices/custom/$id").apply { mkdirs() }.let {
                File(it, "reference.wav").writeText("recording")
                File(it, "meta.json").writeText("""{"id":"$id","name":"Secret $id","origin":"RECORDED"}""")
            }
            File(root, "private/voices/custom/one/emb_hindi.safetensors").writeText("print one")
            assertEquals(listOf("hindi" to "c:two"), voices.syncBootVoices(mapOf("hindi" to "c:two")))
            assertTrue(voices.syncBootVoices(mapOf("hindi" to "c:one", "tamil" to "b:geetha")).isEmpty())
            val files = File(root, "boot").walkTopDown().filter { it.isFile }.map { it.name }.toList()
            assertEquals(setOf("one.safetensors", "one.name"), files.toSet())

            unlocked = false
            val locked = VoiceStore(ctx, AppStorage(File(root, "boot"), { throw AssertionError("touched") }, { false }))
            assertTrue(locked.exists("hindi", "c:one"))
            assertFalse(locked.exists("hindi", "c:two"))
            assertTrue(locked.customMetas().isEmpty())
            assertEquals(listOf("c:one" to "Secret one"), locked.voicesFor("hindi").map { it.id to it.name })

            unlocked = true
            voices.syncBootVoices(emptyMap())
            assertFalse(locked.exists("hindi", "c:one"))
        } finally {
            root.deleteRecursively()
        }
    }
}
