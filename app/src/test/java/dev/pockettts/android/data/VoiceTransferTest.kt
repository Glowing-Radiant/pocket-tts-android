package dev.pockettts.android.data

import android.content.ContextWrapper
import dev.pockettts.core.Audio
import dev.pockettts.core.VoicePrompt
import dev.pockettts.core.Wav
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.math.sin

/** Voice names as Android sees them, and moving voices between phones. */
class VoiceTransferTest {
    @get:Rule val tmp = TemporaryFolder()

    private inner class Phone(name: String) {
        val root: File = tmp.newFolder(name)
        var unlocked = true
        val storage = AppStorage(File(root, "boot"), { File(root, "private") }, { unlocked })
        val voices = VoiceStore(ContextWrapper(null), storage)
        val models = ModelStore(storage, CoroutineScope(Dispatchers.Default)) { voices }
        val system = SystemVoices(models, voices)

        fun install(vararg bundles: String) = bundles.forEach { b ->
            storage.boot("models/$b/.complete").apply { parentFile!!.mkdirs(); writeText("1") }
            val v = Catalog.bundle(b)!!.defaultVoice
            storage.boot("voices/builtin/$b/$v.safetensors").apply { parentFile!!.mkdirs(); writeText("state") }
        }
        fun add(name: String, pitch: Double, origin: VoiceOrigin = VoiceOrigin.RECORDED, emb: VoicePrompt.Embedding? = null) =
            voices.createCustom(name, origin, "note", tone(pitch), true, emb?.let { "hindi" }, emb)
        fun export(vararg ids: String) = ByteArrayOutputStream().also { voices.export(ids.toList(), it) }.toByteArray()
        fun open(file: ByteArray) = voices.openImport(file.inputStream(), File(root, "staging"))
        val staging get() = File(root, "staging")
    }

    private fun tone(pitch: Double) = Audio(FloatArray(48_000) { (0.3 * sin(it * pitch)).toFloat() }, 24_000)
    private fun print(v: Float) = VoicePrompt.Embedding(3, 1024, FloatArray(3 * 1024) { v })

    @Test fun androidSeesTheNamesPeopleSee() {
        val p = Phone("a"); p.install("english_2026-04", "hindi")
        val dad = p.add("Dad", 0.05)
        assertEquals(
            setOf("Alba, English", "Dad, English", "Alba (Kyutai clip), Hindi", "Dad, Hindi"),
            p.system.list().map { it.name }.toSet(),
        )
        assertEquals("c:$dad" to "hindi", p.system.find("Dad, Hindi")!!.let { it.voiceId to it.spec.id })
        assertEquals("Dad, English", p.system.nameOf("english_2026-04", "c:$dad"))
        // Names saved by apps before 0.2.
        assertEquals("c:$dad", p.system.find("pocket-hindi-c-$dad")!!.voiceId)
        assertEquals("b:alba", p.system.find("pocket-english_2026-04-b-alba")!!.voiceId)
        assertNull(p.system.find("Mum, Hindi"))
        p.voices.rename(dad, "पापा")
        assertEquals("c:$dad", p.system.find("पापा, Hindi")!!.voiceId)
        assertNull(p.system.find("Dad, Hindi"))
        p.voices.deleteCustom(dad)
        assertNull(p.system.find("पापा, Hindi"))
    }

    @Test fun twoEnglishModelsKeepTheirVoicesApart() {
        val p = Phone("a"); p.install("english_2026-04", "english_2026-10_wer_rl")
        // The older name must not change: apps have saved it.
        assertEquals("Alba, English", p.system.nameOf("english_2026-04", "b:alba"))
        assertEquals("Alba, English December", p.system.nameOf("english_2026-10_wer_rl", "b:alba"))
        assertEquals("english_2026-10_wer_rl", p.system.find("Alba, English December")!!.spec.id)
    }

    @Test fun aSavedVoiceOutlivesItsModel() {
        val p = Phone("a"); p.install("english_2026-10_wer_rl", "english_18m_refl_2026-10", "hindi")
        val dad = p.add("Dad", 0.05)
        // April was removed, or the settings came from another phone. December stands in, before small.
        for (name in listOf("Alba, English", "pocket-english_2026-04-b-alba"))
            assertEquals(name, "english_2026-10_wer_rl" to "b:alba", p.system.find(name)!!.let { it.spec.id to it.voiceId })
        assertEquals("english_2026-10_wer_rl" to "c:$dad", p.system.find("Dad, English")!!.let { it.spec.id to it.voiceId })
        assertEquals("english_18m_refl_2026-10", p.system.find("Alba, English small")!!.spec.id)
        assertNull("Marius is not on this phone", p.system.find("Marius, English"))
        assertNull("never another language", p.system.find("Alba, German"))
        // While April is there, its names mean April.
        p.install("english_2026-04"); p.voices.refresh()
        assertEquals("english_2026-04", p.system.find("Alba, English")!!.spec.id)
    }

    @Test fun decemberIsTheDefaultUnlessTheUserChose() {
        val (december, small, april) = listOf("english_2026-10_wer_rl", "english_18m_refl_2026-10", "english_2026-04").map { Catalog.bundle(it)!! }
        assertEquals(december, Catalog.preferred(listOf(april, small, december), null))
        assertEquals(april, Catalog.preferred(listOf(april, small, december), april.id))
        assertEquals("a removed choice", december, Catalog.preferred(listOf(small, december), april.id))
        assertEquals(april, Catalog.preferred(listOf(small, april), null))
        assertEquals(small, Catalog.preferred(listOf(small), null))
        val german = Catalog.bundles.filter { it.locale.language == "de" }
        assertEquals("german", Catalog.preferred(german.reversed(), null)!!.id)
        assertNull(Catalog.preferred(emptyList(), "x"))
    }

    @Test fun everyVoiceOfEveryModelHasItsOwnName() {
        val names = Catalog.bundles.flatMap { b -> b.voices.map { "${it.label}, ${SystemVoices.modelLabel(b)}" } }
        assertEquals(names.size, names.toSet().size)
        assertEquals("German 24 layers", SystemVoices.modelLabel(Catalog.bundle("german_24l")!!))
    }

    @Test fun namesStayUnique() {
        val p = Phone("a"); p.install("english_2026-04")
        val one = p.add("Dad", 0.05); val two = p.add("  dad ", 0.06); val alba = p.add("Alba", 0.07)
        assertEquals("Dad", p.voices.customMeta(one)!!.name)
        assertEquals("dad 2", p.voices.customMeta(two)!!.name)
        assertEquals("Alba 2", p.voices.customMeta(alba)!!.name)
        p.voices.rename(two, "dad 2") // its own name is not taken
        assertEquals("dad 2", p.voices.customMeta(two)!!.name)
        p.voices.rename(two, "  ")
        assertEquals("dad 2", p.voices.customMeta(two)!!.name)
        // Two voices that got the same name before names had to be unique.
        val meta = File(p.root, "private/voices/custom/$two/meta.json")
        meta.writeText(meta.readText().replace("dad 2", "Dad"))
        p.voices.refresh()
        val listed = p.system.list().filter { it.voiceId.startsWith("c:") }.map { it.name }
        assertEquals(3, listed.toSet().size)
    }

    @Test fun creationTimeIsStableEvenIfItWasNeverSaved() {
        val p = Phone("a")
        val ids = (1..30).map { p.add("Voice $it", 0.05) }
        for (id in ids) assertTrue(File(p.root, "private/voices/custom/$id/meta.json").readText().contains("createdAt"))
        val old = File(p.root, "private/voices/custom/${ids[0]}/meta.json")
        old.writeText("""{"id":"${ids[0]}","name":"Old","origin":"RECORDED"}""")
        old.setLastModified(1_700_000_000_000)
        assertEquals(1_700_000_000_000, p.voices.customMeta(ids[0])!!.createdAt)
        assertEquals("Old", p.voices.customMetas().last().name)
    }

    @Test fun starredVoiceKeepsItsNameBeforeTheFirstUnlock() {
        val p = Phone("a"); p.install("hindi")
        val dad = p.add("Dad", 0.05, emb = print(0.5f)); p.add("Mum", 0.06)
        assertTrue(p.voices.syncBootVoices(mapOf("hindi" to "c:$dad")).isEmpty())
        val rebooted = AppStorage(File(p.root, "boot"), { error("touched") }, { false })
        val voices = VoiceStore(ContextWrapper(null), rebooted)
        val system = SystemVoices(ModelStore(rebooted, CoroutineScope(Dispatchers.Default)) { voices }, voices)
        assertEquals("c:$dad", system.find("Dad, Hindi")!!.voiceId)
        assertNull(system.find("Mum, Hindi"))
        p.voices.rename(dad, "Papa")
        p.voices.syncBootVoices(mapOf("hindi" to "c:$dad"))
        voices.refresh()
        assertEquals("c:$dad", system.find("Papa, Hindi")!!.voiceId)
    }

    @Test fun exportedVoicesComeBackTheSame() {
        val a = Phone("a"); val b = Phone("b")
        val dad = a.add("पापा", 0.05); val mix = a.add("Mix", 0.06, VoiceOrigin.BLEND, print(0.25f))
        val file = a.export(dad, mix)
        val pending = b.open(file)
        assertEquals(listOf("पापा", "Mix"), pending.names)
        assertTrue("nothing is added before confirming", b.voices.customMetas().isEmpty())
        assertEquals(listOf("पापा", "Mix"), b.voices.finishImport(pending))
        assertFalse(b.staging.exists())
        for (id in listOf(dad, mix)) {
            assertEquals(a.voices.customMeta(id), b.voices.customMeta(id))
            assertArrayEquals(a.voices.referenceFile(id).readBytes(), b.voices.referenceFile(id).readBytes())
        }
        val emb = File(b.root, "private/voices/custom/$mix/emb_hindi.safetensors")
        assertEquals(0.25f, VoicePrompt.Embedding.load(emb).data[0], 0f)

        b.open(file).use { again ->
            assertTrue(again.names.isEmpty())
            assertEquals(listOf("पापा", "Mix"), again.alreadyHere)
        }
        assertFalse(b.staging.exists())
    }

    @Test fun importNeverReplacesAVoice() {
        val a = Phone("a"); val b = Phone("b")
        val dad = a.add("Dad", 0.05)
        val file = a.export(dad)
        val mine = b.add("Dad", 0.09)
        // Same id on this phone, but a different voice.
        val clash = File(b.root, "private/voices/custom/$dad")
        File(b.root, "private/voices/custom/$mine").renameTo(clash)
        File(clash, "meta.json").let { it.writeText(it.readText().replace(mine, dad)) }
        val before = b.voices.referenceFile(dad).readBytes()
        assertEquals(listOf("Dad 2"), b.voices.finishImport(b.open(file)))
        assertArrayEquals(before, b.voices.referenceFile(dad).readBytes())
        assertEquals(setOf("Dad", "Dad 2"), b.voices.customMetas().map { it.name }.toSet())
    }

    @Test fun badFilesAreRefusedAndLeaveNothing() {
        val a = Phone("a"); val b = Phone("b")
        val good = a.export(a.add("Dad", 0.05))
        fun zip(vararg entries: Pair<String, String>) = ByteArrayOutputStream().also { o ->
            ZipOutputStream(o).use { z -> entries.forEach { (n, c) -> z.putNextEntry(ZipEntry(n)); z.write(c.toByteArray()); z.closeEntry() } }
        }.toByteArray()
        fun manifest(id: String, version: Int = 1) =
            """{"format":"pocket-tts-voices","version":$version,"voices":[{"id":"$id","name":"X","origin":"RECORDED"}]}"""
        fun refusal(file: ByteArray): String {
            val e = assertThrows(VoiceFile.InvalidFile::class.java) { b.open(file) }
            assertFalse(b.staging.exists())
            assertTrue(b.voices.customMetas().isEmpty())
            return e.message!!
        }
        assertTrue(refusal("hello, not a zip".toByteArray()).contains("not a Pocket TTS voice file"))
        assertTrue(refusal(ByteArray(0)).contains("not a Pocket TTS voice file"))
        assertTrue(refusal(zip("readme.txt" to "some other zip")).contains("not a Pocket TTS voice file"))
        assertTrue(refusal(good.copyOf(good.size / 2)).contains("damaged"))
        assertTrue(refusal(zip("voices.json" to manifest("0123abcd", version = 9))).contains("newer version"))
        assertTrue(refusal(zip("voices.json" to manifest("0123abcd"))).contains("damaged"))
        assertTrue(refusal(zip("voices.json" to manifest("0123abcd"), "0123abcd/reference.wav" to "not audio")).contains("damaged"))
        assertTrue(refusal(zip("voices.json" to manifest("../../evil"), "../../evil/reference.wav" to "x")).contains("damaged"))
        assertFalse(File(tmp.root.parentFile, "evil").exists())
    }
}
