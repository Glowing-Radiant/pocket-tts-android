package dev.pockettts.android.data

import android.content.Context
import android.icu.util.ULocale
import android.util.Log
import dev.pockettts.android.engine.EngineManager
import dev.pockettts.core.VoicePrompt
import java.io.Closeable
import java.io.File
import java.io.FilterInputStream
import java.io.InputStream
import java.util.Locale
import java.util.UUID

/** Adds models from a file (see [ModelFile]). */
class ModelImporter(
    private val context: Context,
    private val storage: AppStorage,
    private val models: ModelStore,
    private val voices: VoiceStore,
    private val engines: EngineManager,
) {
    /** A model that was read and has spoken, but was not added yet. Close it to discard it. */
    class Pending internal constructor(
        internal val staging: File,
        internal val contents: ModelFile.Contents,
        internal val voices: List<ImportedModel.Voice>,
        internal val layers: Int,
        /** Suggestions for the user. */
        val name: String,
        val languages: String,
        /** Voices in the file that cannot be used. */
        val badVoices: List<String>,
    ) : Closeable {
        val voiceCount: Int get() = voices.size
        val bytes: Long get() = contents.dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
        val credit: String get() = contents.info.credit
        override fun close() { staging.deleteRecursively() }
    }

    /**
     * Reads a model, checks it and lets it speak silently. [onBytes] gets the number of bytes read so
     * far and may throw to stop. Throws [ModelFile.InvalidFile] with a readable message.
     */
    fun open(input: InputStream, onBytes: (Long) -> Unit = {}): Pending {
        // In boot storage, where it will stay: moving it from elsewhere would mean copying it.
        val staging = storage.boot("${ModelStore.IMPORTING}/${UUID.randomUUID()}").apply { mkdirs() }
        try {
            val contents = ModelFile.read(Counting(input, onBytes), staging)
            models.installed().firstOrNull { it.imported && models.isSame(it.id, contents.dir) }
                ?.let { throw ModelFile.InvalidFile("You already have this model. It is called ${it.title}.") }
            val bad = ArrayList<String>()
            val found = contents.voices.mapNotNull { f -> prepare(f, contents.config.conditioningDim) ?: run { bad += f.nameWithoutExtension; null } }
            val canClone = contents.files.any { it.startsWith("mimi_encoder") }
            if (found.isEmpty() && !canClone) throw ModelFile.InvalidFile("This model has no voices, and no voice encoder to make one with (mimi_encoder.onnx).")
            val layers = try {
                engines.tryOut(contents.dir, found.firstOrNull()?.let { File(contents.dir, "voices/${it.file}") })
            } catch (e: Exception) {
                Log.w(TAG, "Imported model does not speak", e)
                // The app's own checks say what is wrong; the others are for developers.
                val why = e.message?.takeIf { e is IllegalStateException || e is IllegalArgumentException } ?: "One of its files is damaged, or of a kind the app does not support."
                throw ModelFile.InvalidFile("This model does not work with this app. $why", e)
            }
            val config = contents.config
            return Pending(
                staging, contents, found, layers,
                name = contents.info.name.ifBlank { pretty(config.bundleName) }.take(MAX_NAME),
                languages = contents.info.languages.joinToString().ifBlank { Languages.guess(config.language, config.bundleName).orEmpty() },
                badVoices = bad,
            )
        } catch (t: Throwable) {
            staging.deleteRecursively()
            throw t
        }
    }

    /** What the user typed as language(s), or null if it is not understood. */
    fun languages(text: String): List<Locale>? = Languages.parseList(text) { ULocale.addLikelySubtags(ULocale(it)).country }

    /** Adds [pending] under [name], speaking [locales], the main one first. */
    fun finish(pending: Pending, name: String, locales: List<Locale>): BundleSpec = pending.use { p ->
        val id = ImportedModel.PREFIX + UUID.randomUUID().toString().substring(0, 8)
        val title = SystemVoices.unique(name.trim().replace(Regex("\\s+"), " ").ifEmpty { "Imported model" }.take(MAX_NAME), Catalog.bundles.map { it.title })
        // Android's voice names say the language already: "Alba, Czech Vvolhejn", not "Alba, Czech Czech Vvolhejn".
        val language = locales.first().getDisplayLanguage(Locale.ENGLISH)
        val edition = SystemVoices.unique(title.removePrefix(language).trim().ifEmpty { "imported" }, Catalog.bundles.map { it.edition } + listOf("6 layers", "24 layers"))
        val mine = voices.customMetas().map { it.name }.toMutableList()
        val model = ImportedModel(
            id, title, edition, locales.map { it.toLanguageTag() }, p.layers, (p.bytes shr 20).toInt(),
            p.contents.info.credit.take(500), p.contents.info.sampleText.take(500), p.contents.files,
            p.voices.map { v -> v.copy(label = SystemVoices.unique(v.label, mine).also { mine += it }) },
        )
        try {
            for (v in model.voices) {
                val to = storage.boot("${VoiceStore.BUILTIN}/$id/${v.file}").apply { parentFile!!.mkdirs() }
                check(File(p.contents.dir, "voices/${v.file}").renameTo(to)) { "Could not store the voice ${v.label}." }
            }
            File(p.contents.dir, "voices").deleteRecursively()
            models.add(model, p.contents.dir)
        } catch (t: Throwable) {
            storage.delete("${VoiceStore.BUILTIN}/$id")
            throw t
        }
        voices.refresh()
        model.toSpec()
    }

    /** Makes one voice of the file usable, or returns null. */
    private fun prepare(f: File, dim: Int): ImportedModel.Voice? = runCatching {
        val name = f.nameWithoutExtension
        val key = name.lowercase().replace(Regex("[^a-z0-9]+"), "_").trim('_').ifEmpty { "voice" }
        // Different names can give the same key.
        fun free(suffix: String) = (sequenceOf(key) + generateSequence(2) { it + 1 }.map { "$key$it" })
            .first { k -> f.parentFile!!.list().orEmpty().none { it != f.name && (it == "$k.safetensors" || it.startsWith("$k.clip.")) } }.let { it to "$it$suffix" }
        val (k, file) = when (f.extension.lowercase()) {
            "bin", "safetensors" -> {
                val prompt = VoicePrompt.load(f)
                if (prompt is VoicePrompt.Embedding) require(prompt.dim == dim && prompt.frames in 1..2000 && prompt.data.all { it.isFinite() })
                free(".safetensors").also { (_, to) ->
                    if (f.extension.lowercase() == "bin") { (prompt as VoicePrompt.Embedding).save(File(f.parentFile, to)); f.delete() }
                    else check(f.name == to || f.renameTo(File(f.parentFile, to)))
                }
            }
            else -> {
                require(voices.readClip(f).durationSec in 0.5..120.0)
                free(".clip.${f.extension.lowercase()}").also { (_, to) -> check(f.renameTo(File(f.parentFile, to))) }
            }
        }
        ImportedModel.Voice(k, Catalog.builtin(name)?.label ?: pretty(name), file)
    }.onFailure { Log.w(TAG, "Skipping voice ${f.name}", it) }.getOrNull()

    private fun pretty(name: String) = name.split(Regex("[_\\s]+|-(?!\\d)")).filter { it.isNotEmpty() }
        .joinToString(" ") { w -> w.replaceFirstChar { it.uppercase() } }

    private class Counting(input: InputStream, val onBytes: (Long) -> Unit) : FilterInputStream(input) {
        private var total = 0L
        override fun read(): Int = super.read().also { if (it >= 0) onBytes(++total) }
        override fun read(b: ByteArray, off: Int, len: Int): Int = super.read(b, off, len).also { if (it > 0) { total += it; onBytes(total) } }
    }

    private companion object {
        const val TAG = "ModelImporter"
        const val MAX_NAME = 60
    }
}
