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
import java.io.File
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
 */
class VoiceStore(private val context: Context) {
    private val builtinRoot = File(context.filesDir, "voices/builtin")
    private val customRoot = File(context.filesDir, "voices/custom")
    private val json = Json { ignoreUnknownKeys = true; prettyPrint = true }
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

    // ------------------------------------------------------------------ built-in

    /** A built-in voice's precomputed transformer state (Kyutai or repo voices). */
    fun builtinFile(bundle: String, key: String) = File(builtinRoot, "$bundle/$key.safetensors")

    /** A built-in voice's audio prompt, cloned on the phone (models without precomputed voices). */
    fun builtinClip(bundle: String, key: String): File? =
        File(builtinRoot, bundle).listFiles()?.firstOrNull { it.name.startsWith("$key.clip.") }

    /** Cached speaker embedding of a clip voice. */
    fun builtinClipEmbedding(bundle: String, key: String) = File(builtinRoot, "$bundle/$key.emb.safetensors")

    fun hasBuiltin(bundle: String, key: String) = builtinFile(bundle, key).exists() || builtinClip(bundle, key) != null

    suspend fun downloadBuiltin(bundle: String, key: String) {
        if (hasBuiltin(bundle, key)) return
        val spec = Catalog.bundle(bundle) ?: error("Unknown model $bundle")
        val v = spec.voice(key) ?: error("Unknown voice $key for $bundle")
        val url = Catalog.voiceUrl(spec, v)
        val f = if (v.kind == BuiltinVoice.Kind.CLIP) {
            File(builtinRoot, "$bundle/$key.clip.${url.substringAfterLast('.').lowercase().take(5)}")
        } else builtinFile(bundle, key)
        Downloader.download(url, f) {}
        changed()
    }

    fun deleteBuiltin(bundle: String, key: String) {
        builtinFile(bundle, key).delete()
        builtinClip(bundle, key)?.delete()
        builtinClipEmbedding(bundle, key).delete()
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

    private fun customDir(id: String) = File(customRoot, id)
    fun referenceFile(id: String) = File(customDir(id), "reference.wav")
    private fun embeddingFile(id: String, bundle: String) = File(customDir(id), "emb_$bundle.safetensors")

    fun customMetas(): List<CustomMeta> =
        (customRoot.listFiles() ?: emptyArray()).mapNotNull { d ->
            runCatching { json.decodeFromString(CustomMeta.serializer(), File(d, "meta.json").readText()) }.getOrNull()
                ?.takeIf { referenceFile(it.id).exists() }
        }.sortedByDescending { it.createdAt }

    fun customMeta(id: String): CustomMeta? = runCatching {
        json.decodeFromString(CustomMeta.serializer(), File(customDir(id), "meta.json").readText())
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
        File(dir, "meta.json").writeText(json.encodeToString(CustomMeta.serializer(), CustomMeta(id, name.trim().ifEmpty { "Voice $id" }, origin, note, consent = consent)))
        changed()
        return id
    }

    fun rename(id: String, name: String) {
        val m = customMeta(id) ?: return
        File(customDir(id), "meta.json").writeText(json.encodeToString(CustomMeta.serializer(), m.copy(name = name)))
        changed()
    }

    fun deleteCustom(id: String) { customDir(id).deleteRecursively(); changed() }

    fun referenceAudio(id: String): Audio = Wav.read(referenceFile(id))

    /** The speaker embedding of a custom voice for one model (computed once, then cached). */
    fun customEmbedding(id: String, bundle: String, engine: PocketTtsEngine): VoicePrompt.Embedding {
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
        val custom = customMetas().map {
            VoiceEntry("c:${it.id}", it.name, false, describe(it), null, it.createdAt)
        }
        return builtins + custom
    }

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
        id.startsWith("c:") -> Catalog.bundle(bundle)?.canClone == true && referenceFile(id.removePrefix("c:")).exists()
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
}
