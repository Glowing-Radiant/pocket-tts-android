package dev.pockettts.android.data

import android.content.ContextWrapper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.After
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
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Models brought by the user: what is taken from the file, and how they live among the listed ones. */
class ModelFileTest {
    @get:Rule val tmp = TemporaryFolder()

    @After fun forget() { Catalog.imported = emptyList() }

    private val bundle = """{"bundle_name": "czech-someone", "tokenizer_file": "tokenizer.model", "insert_bos_before_voice": true, "bos_before_voice_file": "bos_before_voice.npy"}"""
    private val model = mapOf(
        "bundle.json" to bundle, "tokenizer.model" to "t", "bos_before_voice.npy" to "b", "text_conditioner_int8.onnx" to "1",
        "flow_lm_main_int4.onnx" to "2", "flow_lm_main_int4.onnx.data" to "3", "flow_lm_flow.onnx" to "4", "mimi_decoder.onnx" to "5",
    )

    private fun zip(entries: Map<String, String>) = ByteArrayOutputStream().also { out ->
        ZipOutputStream(out).use { z -> entries.forEach { (n, c) -> z.putNextEntry(ZipEntry(n)); z.write(c.toByteArray()); z.closeEntry() } }
    }.toByteArray()

    private fun read(file: ByteArray, space: Long = Long.MAX_VALUE) = ModelFile.read(file.inputStream(), tmp.newFolder()) { space }
    private fun complaint(file: ByteArray, space: Long = Long.MAX_VALUE) = assertThrows(ModelFile.InvalidFile::class.java) { read(file, space) }.message!!

    @Test fun readsAModelAtTheTopOrInAFolder() {
        for (prefix in listOf("", "czech/", "a/b c/")) {
            val m = read(zip((model + mapOf("voices/Jana Nová.wav" to "w", "voices/readme.txt" to "x", "README.md" to "x")).mapKeys { prefix + it.key }))
            assertEquals(model.keys.sorted(), m.files)
            assertEquals(listOf("Jana Nová.wav"), m.voices.map { it.name })
            assertEquals("czech-someone", m.config.bundleName)
        }
        val named = read(zip(model + (ModelFile.INFO to """{"name": "Mine", "languages": ["cs"], "new": 1}""")))
        assertEquals("Mine" to listOf("cs"), named.info.name to named.info.languages)
    }

    @Test fun writesNothingOutsideItsFolder() {
        val dir = tmp.newFolder()
        val evil = zip(mapOf("../../bundle.json" to "evil", "../voices/a.wav" to "evil", "/etc/x.model" to "evil", "..\\evil.npy" to "evil"))
        assertThrows(ModelFile.InvalidFile::class.java) { ModelFile.read(evil.inputStream(), File(dir, "in").apply { mkdirs() }) }
        assertEquals(listOf("in"), dir.list()!!.toList())
        // Nor may bundle.json point elsewhere.
        assertTrue("../secret.model" in complaint(zip(model + ("bundle.json" to bundle.replace("tokenizer.model", "../secret.model")))))
    }

    @Test fun saysWhatIsWrong() {
        assertTrue("not a Pocket TTS model" in complaint("hello".toByteArray()))
        assertTrue("not a Pocket TTS model" in complaint(zip(mapOf("photo.jpg" to "x"))))
        assertTrue("not been converted" in complaint(zip(mapOf("model.safetensors" to "x", "config.yaml" to "x"))))
        assertTrue("Missing: flow_lm_main, bos_before_voice.npy" in complaint(zip(model - "flow_lm_main_int4.onnx" - "bos_before_voice.npy")))
        assertTrue("more than one model" in complaint(zip(model.mapKeys { "a/${it.key}" } + model.mapKeys { "b/${it.key}" })))
        assertTrue("damaged" in complaint(zip(model + ("bundle.json" to "{"))))
        assertTrue("newer version" in complaint(zip(model + ("bundle.json" to """{"flow_type": "future"}"""))))
        assertTrue("free space" in complaint(zip(model), space = 1000))
        val whole = zip(model + ("mimi_encoder.onnx" to (1..5000).joinToString()))
        assertTrue(complaint(whole.copyOf(whole.size / 2)).let { "damaged" in it || "Missing" in it })
    }

    @Test fun tellsModelsFromVoices() {
        assertEquals(true, ModelFile.looksLikeModel(zip(mapOf("x/README.md" to "") + model.mapKeys { "x/${it.key}" }).inputStream()))
        assertEquals(false, ModelFile.looksLikeModel(zip(mapOf("voices.json" to "{}")).inputStream()))
        assertNull(ModelFile.looksLikeModel("hello".byteInputStream()))
    }

    @Test fun understandsLanguages() {
        val region = { l: String -> mapOf("cs" to "CZ", "pt" to "BR", "en" to "US")[l].orEmpty() }
        for (t in listOf("Czech", "czech ", "čeština", "cs", "ces", "cs-CZ")) assertEquals(t, Locale("cs", "CZ"), Languages.parse(t, region))
        assertEquals(Locale("pt", "PT"), Languages.parse("pt-PT", region))
        assertNull(Languages.parse("Klingonish", region))
        assertEquals(listOf("cs", "en"), Languages.parseList("Czech, English, cs", region)!!.map { it.language })
        assertNull(Languages.parseList("Czech, Klingonish", region))
        assertNull(Languages.parseList(" , ", region))
        assertEquals("Czech", Languages.guess("czech-vvolhejn"))
        assertEquals("English", Languages.guess("english_2026-10"))
        assertNull(Languages.guess("indic-thanushttk"))
    }

    @Test fun livesAmongTheListedModels() {
        val storage = AppStorage(tmp.newFolder("boot"), { File(tmp.root, "private") }, { true })
        val voices = VoiceStore(ContextWrapper(null), storage)
        fun start() = ModelStore(storage, CoroutineScope(Dispatchers.Default)) { voices }
        fun unpacked() = storage.boot("${ModelStore.IMPORTING}/x").also { d -> d.mkdirs(); model.forEach { (n, c) -> File(d, n).writeText(c) } }
        val mine = ImportedModel(
            "import_12345678", "Czech Someone", "Someone", listOf("cs-CZ", "en-US"), 3, 9, "", "Ahoj", model.keys.toList() + "mimi_encoder.onnx",
            listOf(ImportedModel.Voice("jana", "Jana", "jana.safetensors")),
        )
        var models = start()
        storage.boot("models/english_2026-04/.complete").apply { parentFile!!.mkdirs(); writeText("1") }
        storage.boot("voices/builtin/${mine.id}/jana.safetensors").apply { parentFile!!.mkdirs(); writeText("v") }
        models.add(mine, unpacked())
        assertTrue(models.isSame(mine.id, unpacked()))
        File(unpacked(), "tokenizer.model").writeText("u")
        assertFalse(models.isSame(mine.id, storage.boot("${ModelStore.IMPORTING}/x")))

        repeat(2) {
            assertEquals(listOf("english_2026-04", mine.id), models.installed().map { it.id })
            assertEquals(BundleStatus.Installed, models.status.value[mine.id])
            assertEquals(setOf("Jana, Czech Someone", "Jana, English Someone"), SystemVoices(models, voices).list().filter { it.spec.imported }.map { it.name }.toSet())
            assertTrue(Catalog.bundle(mine.id)!!.canClone)
            assertEquals("Ahoj", Catalog.sampleText(mine.id))
            // Fewer layers, but only the default where there is no other.
            assertEquals("english_2026-04", Catalog.preferred(models.installed(), null, "en")!!.id)
            assertEquals(mine.id, Catalog.preferred(models.installed(), mine.id, "en")!!.id)
            assertEquals(mine.id, Catalog.preferred(models.installed().filter { it.localeFor("cs") != null }, null, "cs")!!.id)
            models = start() // the app starts again
            assertFalse("left over", storage.boot(ModelStore.IMPORTING).exists())
        }
        models.delete(mine.id)
        assertNull(Catalog.bundle(mine.id))
        assertFalse(mine.id in models.status.value)
        assertFalse(storage.boot("models/${mine.id}").exists() || storage.boot("voices/builtin/${mine.id}").exists())
        assertEquals(listOf("english_2026-04"), start().installed().map { it.id })
    }
}
