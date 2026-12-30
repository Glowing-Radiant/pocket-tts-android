package dev.pockettts.android.data

import android.content.Context
import dev.pockettts.android.audio.AudioDecoder
import dev.pockettts.core.Audio
import dev.pockettts.core.AudioOps
import dev.pockettts.core.PocketTtsEngine
import dev.pockettts.core.VoicePrompt
import dev.pockettts.core.Wav
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.Closeable
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.util.UUID

/** How a custom voice came to be. */
enum class VoiceOrigin { RECORDED, IMPORTED, LIBRARY, REMIX, BLEND }

/** A voice as listed in the UI and exposed to Android. */
data class VoiceEntry(
    /** `b:<key>` for a built-in voice, `c:<uuid>` for a custom one. */
    val id: String,
    val name: String,
    val builtin: Boolean,
    val subtitle: String,
    val gender: String? = null,
    val createdAt: Long = 0,
)

/**
 * Built-in voices are model-specific transformer states downloaded per language.
 * Custom voices are stored as a reference recording (the source of truth, usable by every
 * language model) plus a per-model cache of the speaker embedding computed from it.
 *
 * Built-in voices live in boot storage, custom voices in private storage (see [AppStorage]).
 * For the lock screen after a reboot, [syncBootVoices] keeps a copy of just the embedding and
 * the name of each model's default custom voice in boot storage, never a recording.
 */
class VoiceStore(private val context: Context, private val storage: AppStorage) {
    // encodeDefaults: createdAt must be written even when it equals its default, the current time.
    private val json = Json { ignoreUnknownKeys = true; prettyPrint = true; encodeDefaults = true }
    private val _revision = MutableStateFlow(0)
    /** Bumps on every change of the voice list. */
    val revision: StateFlow<Int> = _revision

    @Serializable
    data class CustomMeta(
        val id: String,
        val name: String,
        val origin: VoiceOrigin,
        val note: String = "",
        val createdAt: Long = System.currentTimeMillis(),
        val consent: Boolean = false,
    )

    private fun changed() { _revision.value++ }

    /** Announces that the voice list may differ, after private storage became readable. */
    fun refresh() = changed()

    /** Moves built-in voices of an install from before 0.2 to boot storage. Blocking; needs private storage. */
    fun migrate() {
        for (dir in storage.private(BUILTIN).listFiles().orEmpty()) {
            for (f in dir.listFiles().orEmpty()) {
                val p = "$BUILTIN/${dir.name}/${f.name}"
                when {
                    f.name.endsWith(".part") -> f.delete()
                    storage.boot(p).exists() -> storage.dropCopied(p)
                    else -> storage.copyToBoot(p)
                }
            }
            dir.delete() // only succeeds once it is empty
        }
    }

    // ------------------------------------------------------------------ built-in

    /** A built-in voice's precomputed transformer state (Kyutai or repo voices). */
    fun builtinFile(bundle: String, key: String) = storage.locate("$BUILTIN/$bundle/$key.safetensors")

    /** A built-in voice's audio prompt, cloned on the phone (models without precomputed voices). */
    fun builtinClip(bundle: String, key: String): File? =
        listOfNotNull(storage.boot("$BUILTIN/$bundle"), if (storage.isUnlocked) storage.private("$BUILTIN/$bundle") else null)
            .firstNotNullOfOrNull { dir ->
                dir.listFiles()?.firstOrNull { it.name.startsWith("$key.clip.") && !it.name.endsWith(".part") }
            }

    /** Cached speaker embedding of a clip voice. */
    fun builtinClipEmbedding(bundle: String, key: String) = storage.locate("$BUILTIN/$bundle/$key.emb.safetensors")

    fun hasBuiltin(bundle: String, key: String) = builtinFile(bundle, key).exists() || builtinClip(bundle, key) != null

    suspend fun downloadBuiltin(bundle: String, key: String) {
        if (hasBuiltin(bundle, key)) return
        val spec = Catalog.bundle(bundle) ?: error("Unknown model $bundle")
        val v = spec.voice(key) ?: error("Unknown voice $key for $bundle")
        val url = Catalog.voiceUrl(spec, v)
        val f = if (v.kind == BuiltinVoice.Kind.CLIP) {
            storage.boot("$BUILTIN/$bundle/$key.clip.${url.substringAfterLast('.').lowercase().take(5)}")
        } else builtinFile(bundle, key)
        Downloader.download(url, f) {}
        changed()
    }

    fun deleteBuiltin(bundle: String, key: String) {
        val clip = builtinClip(bundle, key)?.name
        for (name in listOfNotNull("$key.safetensors", clip, "$key.emb.safetensors")) storage.delete("$BUILTIN/$bundle/$name")
        changed()
    }

    /** Decodes any reference clip (WAV directly, other formats with Android's decoders). */
    fun readClip(f: File): Audio =
        if (f.name.endsWith(".wav")) Wav.read(f) else AudioDecoder.decode(context, android.net.Uri.fromFile(f))

    /** Speaker embedding of a clip voice for its model (computed once, then cached). */
    fun builtinClipPrompt(bundle: String, key: String, engine: PocketTtsEngine): VoicePrompt.Embedding {
        val cache = builtinClipEmbedding(bundle, key)
        if (cache.exists()) runCatching { return VoicePrompt.Embedding.load(cache) }
        val clip = builtinClip(bundle, key) ?: error("Voice $key is not downloaded for $bundle")
        val emb = engine.encodeVoice(prepareReference(readClip(clip)))
        emb.save(cache)
        return emb
    }

    // ------------------------------------------------------------------ custom

    private fun customDir(id: String) = storage.private("$CUSTOM/$id")
    fun referenceFile(id: String) = File(customDir(id), "reference.wav")
    /** A voice print only fits the version of the model that made it. */
    private fun printKey(bundle: String): String {
        val installed = storage.locate("models/$bundle").exists()
        val version = if (installed) ModelStore.installedVersion(storage, bundle) else Catalog.bundle(bundle)?.version ?: 1
        return if (version > 1) "$bundle-v$version" else bundle
    }
    private fun embeddingFile(id: String, bundle: String) = File(customDir(id), "emb_${printKey(bundle)}.safetensors")
    private fun bootEmbeddingPath(id: String, bundle: String) = "$BOOT_CUSTOM/${printKey(bundle)}/$id.safetensors"
    /** Apps ask for a voice by its name, before the first unlock too. */
    private fun bootNamePath(id: String, bundle: String) = "$BOOT_CUSTOM/${printKey(bundle)}/$id.name"

    /**
     * Makes boot storage hold the embeddings and names of exactly the custom voices in [defaults] (model id
     * to voice id). Returns the ones whose embedding was not computed yet. Needs private storage.
     */
    @Synchronized
    fun syncBootVoices(defaults: Map<String, String>): List<Pair<String, String>> {
        val wanted = defaults.filterValues { it.startsWith("c:") }
        val missing = ArrayList<Pair<String, String>>()
        val keep = HashSet<File>()
        for ((bundle, voice) in wanted) {
            val id = voice.removePrefix("c:")
            val src = embeddingFile(id, bundle)
            val path = bootEmbeddingPath(id, bundle)
            val dst = storage.boot(path)
            keep.add(dst)
            if (!src.exists()) missing.add(bundle to voice)
            else if (!dst.exists() || dst.length() != src.length()) storage.mirrorToBoot(src, path)
            val name = voicesFor(bundle).firstOrNull { it.id == voice }?.name ?: continue
            val nameFile = storage.boot(bootNamePath(id, bundle))
            keep.add(nameFile)
            if (!nameFile.exists() || nameFile.readText() != name) storage.writeToBoot(name.byteInputStream(), bootNamePath(id, bundle))
        }
        storage.boot(BOOT_CUSTOM).walkBottomUp().filter { it.isFile && it !in keep }.forEach { it.delete() }
        return missing
    }

    fun customMetas(): List<CustomMeta> =
        (if (storage.isUnlocked) storage.private(CUSTOM).listFiles().orEmpty() else emptyArray()).mapNotNull { d ->
            readMeta(d)?.takeIf { referenceFile(it.id).exists() }
        }.sortedByDescending { it.createdAt }

    fun customMeta(id: String): CustomMeta? = readMeta(customDir(id))

    private fun readMeta(dir: File): CustomMeta? = runCatching {
        val f = File(dir, "meta.json")
        val text = f.readText()
        val meta = json.decodeFromString(CustomMeta.serializer(), text)
        // Versions before 0.2 sometimes left the time out.
        if ("\"createdAt\"" in text) meta else meta.copy(createdAt = f.lastModified())
    }.getOrNull()

    /**
     * Saves a new custom voice from a reference recording. If [embedding] was already computed
     * for [bundle] it is cached right away.
     */
    fun createCustom(
        name: String, origin: VoiceOrigin, note: String, reference: Audio, consent: Boolean,
        bundle: String? = null, embedding: VoicePrompt.Embedding? = null,
    ): String {
        val id = UUID.randomUUID().toString().substring(0, 8)
        val dir = customDir(id).apply { mkdirs() }
        Wav.write(File(dir, "reference.wav"), reference)
        if (bundle != null && embedding != null) embedding.save(embeddingFile(id, bundle))
        writeMeta(CustomMeta(id, freeName(name.ifBlank { "Voice $id" }), origin, note, consent = consent))
        changed()
        return id
    }

    private fun writeMeta(m: CustomMeta) =
        File(customDir(m.id), "meta.json").writeText(json.encodeToString(CustomMeta.serializer(), m))

    /** [name] tidied up, with a number added if another voice already has it. Android needs unique names. */
    private fun freeName(name: String, exceptId: String? = null) = SystemVoices.unique(
        name.trim().replace(Regex("\\s+"), " ").take(80),
        customMetas().filter { it.id != exceptId }.map { it.name } + builtinLabels(),
    )

    fun rename(id: String, name: String) {
        val m = customMeta(id) ?: return
        if (name.isBlank()) return
        writeMeta(m.copy(name = freeName(name, exceptId = id)))
        changed()
    }

    // ------------------------------------------------------------------ voice files

    /** Writes custom voices as a voice file (see [VoiceFile]) and closes [out]. */
    fun export(ids: List<String>, out: OutputStream) = VoiceFile.write(out, ids.mapNotNull { customMeta(it) }.map { m ->
        val embeddings = if (m.origin != VoiceOrigin.BLEND) emptyList() else
            customDir(m.id).listFiles().orEmpty().filter { it.name.startsWith("emb_") && it.name.endsWith(".safetensors") }
        VoiceFile.Item(m, referenceFile(m.id), embeddings)
    })

    /** A voice file that was read and checked but not added yet. Close it to discard the unpacked copy. */
    class PendingImport(internal val dir: File, internal val items: List<VoiceFile.Item>, val alreadyHere: List<String>) : Closeable {
        /** Names of the voices that would be added. */
        val names: List<String> get() = items.map { it.meta.name }
        override fun close() { dir.deleteRecursively() }
    }

    /** Reads a voice file, unpacking it into [dir]. Throws [VoiceFile.InvalidFile] with a readable message. */
    fun openImport(input: InputStream, dir: File = File(context.cacheDir, "import-${UUID.randomUUID()}")): PendingImport {
        dir.mkdirs()
        try {
            val mine = customMetas()
            val (known, new) = VoiceFile.read(input, dir).partition { item ->
                mine.any { m ->
                    val f = referenceFile(m.id)
                    f.length() == item.reference.length() && f.readBytes().contentEquals(item.reference.readBytes())
                }
            }
            return PendingImport(dir, new, known.map { it.meta.name })
        } catch (t: Throwable) {
            dir.deleteRecursively()
            throw t
        }
    }

    /** Adds the voices of [pending] and returns the names they got. */
    fun finishImport(pending: PendingImport): List<String> = pending.use {
        val names = it.items.map { item ->
            // Keeping the id lets a restored voice be the starred one again; a different voice with that id wins.
            val id = item.meta.id.takeIf { id -> !customDir(id).exists() } ?: UUID.randomUUID().toString().substring(0, 8)
            val dir = customDir(id).apply { mkdirs() }
            for (f in item.embeddings) f.copyTo(File(dir, f.name))
            item.reference.copyTo(referenceFile(id))
            val name = freeName(item.meta.name.ifBlank { "Voice $id" })
            writeMeta(item.meta.copy(id = id, name = name)) // last: a voice without it is not listed
            name
        }
        if (names.isNotEmpty()) changed()
        names
    }

    fun deleteCustom(id: String) { customDir(id).deleteRecursively(); changed() }

    fun referenceAudio(id: String): Audio = Wav.read(referenceFile(id))

    /** The speaker embedding of a custom voice for one model (computed once, then cached). */
    fun customEmbedding(id: String, bundle: String, engine: PocketTtsEngine): VoicePrompt.Embedding {
        if (!storage.isUnlocked) return VoicePrompt.Embedding.load(storage.boot(bootEmbeddingPath(id, bundle)))
        val f = embeddingFile(id, bundle)
        if (f.exists()) runCatching { return VoicePrompt.Embedding.load(f) }
        val emb = engine.encodeVoice(referenceAudio(id))
        emb.save(f)
        return emb
    }

    // ------------------------------------------------------------------ listing

    /**
     * Voices usable with [bundle]: its downloaded built-ins, then every custom voice (custom
     * voices need the model's voice encoder).
     */
    fun voicesFor(bundle: String): List<VoiceEntry> {
        val spec = Catalog.bundle(bundle) ?: return emptyList()
        val builtins = spec.voices.filter { hasBuiltin(bundle, it.key) }.map {
            VoiceEntry("b:${it.key}", it.label, true, "Built-in · ${it.gender}", it.gender)
        }
        if (!spec.canClone) return builtins
        if (!storage.isUnlocked) {
            // Only the voices that can speak now are known.
            return builtins + storage.boot("$BOOT_CUSTOM/${printKey(bundle)}").listFiles().orEmpty()
                .filter { it.name.endsWith(".safetensors") }
                .map { f ->
                    val id = f.name.removeSuffix(".safetensors")
                    val name = storage.boot(bootNamePath(id, bundle)).takeIf { it.exists() }?.readText() ?: "Custom voice"
                    VoiceEntry("c:$id", name, false, "")
                }
        }
        return builtins + customVoices()
    }

    /** Every custom voice, newest first, under a name no other voice has. */
    fun customVoices(): List<VoiceEntry> {
        val metas = customMetas()
        // Voices saved before names had to be unique may still share one; the oldest keeps it.
        val taken = builtinLabels()
        val names = metas.sortedBy { it.createdAt }.associate { m -> m.id to SystemVoices.unique(m.name, taken).also { taken.add(it) } }
        return metas.map { VoiceEntry("c:${it.id}", names.getValue(it.id), false, describe(it), null, it.createdAt) }
    }

    private fun builtinLabels() = Catalog.bundles.flatMapTo(ArrayList()) { b -> b.voices.map { it.label } }

    fun displayName(id: String, bundle: String? = null): String = when {
        id.startsWith("b:") -> {
            val key = id.removePrefix("b:")
            bundle?.let { Catalog.bundle(it)?.voice(key)?.label }
                ?: Catalog.bundles.firstNotNullOfOrNull { it.voice(key) }?.label ?: key
        }
        id.startsWith("c:") -> customMeta(id.removePrefix("c:"))?.name ?: id
        else -> id
    }

    fun exists(bundle: String, id: String): Boolean = when {
        id.startsWith("b:") -> hasBuiltin(bundle, id.removePrefix("b:"))
        id.startsWith("c:") -> Catalog.bundle(bundle)?.canClone == true && id.removePrefix("c:").let {
            if (storage.isUnlocked) referenceFile(it).exists() else storage.boot(bootEmbeddingPath(it, bundle)).exists()
        }
        else -> false
    }

    private fun describe(m: CustomMeta) = when (m.origin) {
        VoiceOrigin.RECORDED -> "Cloned from a recording"
        VoiceOrigin.IMPORTED -> "Cloned from an audio file"
        VoiceOrigin.LIBRARY -> "Cloned from Kyutai's voice library"
        VoiceOrigin.REMIX -> "Remixed voice"
        VoiceOrigin.BLEND -> "Blended voice"
    } + if (m.note.isNotBlank()) " · ${m.note}" else ""

    /** Prepares a clip for cloning: mono 24 kHz, trimmed, normalised, at most [maxSec] seconds. */
    fun prepareReference(audio: Audio, maxSec: Double = 15.0): Audio {
        var pcm = if (audio.sampleRate != 24000) AudioOps.resample(audio.samples, audio.sampleRate, 24000) else audio.samples
        pcm = AudioOps.trimSilence(pcm, 24000)
        if (pcm.size > maxSec * 24000) pcm = pcm.copyOf((maxSec * 24000).toInt())
        return Audio(AudioOps.normalize(pcm, 0.9f), 24000)
    }

    companion object {
        const val BUILTIN = "voices/builtin"
        private const val CUSTOM = "voices/custom"
        private const val BOOT_CUSTOM = "voices/boot-custom"
    }
}
