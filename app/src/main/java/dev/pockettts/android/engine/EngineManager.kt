package dev.pockettts.android.engine

import android.util.Log
import dev.pockettts.android.data.Catalog
import dev.pockettts.android.data.ModelStore
import dev.pockettts.android.data.Prefs
import dev.pockettts.android.data.VoiceStore
import dev.pockettts.core.Audio
import dev.pockettts.core.AudioOps
import dev.pockettts.core.BackgroundPasses
import dev.pockettts.core.EngineOptions
import dev.pockettts.core.NumberText
import dev.pockettts.core.PocketTtsEngine
import dev.pockettts.core.SynthesisParams
import dev.pockettts.core.SynthesisStats
import dev.pockettts.core.VoicePrompt
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import kotlin.random.Random

/**
 * Owns the loaded models and their conditioned voices. The two most recently used models stay
 * in memory (~250 MB each), so a bilingual user can switch, e.g. English TalkBack and a Hindi
 * article, without reloading. Shared by the system TTS service and the companion app; a new job
 * pre-empts the previous one so a screen reader never waits behind the playground.
 */
class EngineManager(
    private val models: ModelStore,
    private val voices: VoiceStore,
    private val prefs: Prefs,
) {
    private class Loaded(val engine: PocketTtsEngine) {
        val voices = object : LinkedHashMap<String, PocketTtsEngine.ConditionedVoice>(4, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, PocketTtsEngine.ConditionedVoice>): Boolean {
                if (size > MAX_VOICES) { eldest.value.close(); return true }
                return false
            }
        }
    }

    /** Guards [loaded]; never held while a model loads or speaks. */
    private val lock = Any()
    private val loaded = LinkedHashMap<String, Loaded>(4, 0.75f, true)
    /** One lock per model, held while it loads or conditions a voice. */
    private val bundleLocks = ConcurrentHashMap<String, Any>()
    @Volatile private var current: PocketTtsEngine.CancelToken? = null
    private val background = BackgroundPasses()

    fun isLoaded(bundle: String): Boolean = synchronized(lock) { bundle in loaded }

    private fun bundleLock(bundle: String) = bundleLocks.getOrPut(bundle) { Any() }

    private fun loadedOrNull(bundle: String): Loaded? = synchronized(lock) { loaded[bundle] }

    private fun load(bundle: String): Loaded {
        loadedOrNull(bundle)?.let { return it }
        synchronized(bundleLock(bundle)) {
            loadedOrNull(bundle)?.let { return it }
            require(models.isInstalled(bundle)) { "Model $bundle is not installed" }
            val e = PocketTtsEngine(models.dir(bundle), options(Catalog.bundle(bundle)?.let { NumberWords.of(it.locale) }))
            Log.i(TAG, "Loaded $bundle in ${e.loadMs} ms")
            val l = Loaded(e)
            val evicted = ArrayList<Loaded>()
            synchronized(lock) {
                loaded[bundle] = l
                val it = loaded.entries.iterator()
                while (loaded.size > MAX_ENGINES && it.hasNext()) {
                    val eldest = it.next()
                    if (eldest.key == bundle) continue
                    evicted.add(eldest.value); it.remove()
                    Log.i(TAG, "Unloading ${eldest.key}")
                }
            }
            evicted.forEach { closeLoaded(it) } // waits for any synthesis in progress on it
            return l
        }
    }

    private fun options(numbers: NumberText?) = EngineOptions(
        lmThreads = prefs.lmThreads.coerceIn(1, 8),
        decoderThreads = 2,
        decoderPrecision = if (prefs.int8Decoder) EngineOptions.Precision.INT8 else EngineOptions.Precision.FP32,
        // Measured on a Snapdragon 7s Gen 3: XNNPACK cuts decoder time ~20%.
        decoderXnnpack = true,
        numbers = numbers,
    )

    /**
     * Lets the model in [dir] speak a little without playing it, with the voice in [voiceFile] or else
     * one made with its encoder. Returns its number of layers, or throws if it does not work.
     */
    fun tryOut(dir: File, voiceFile: File?): Int = PocketTtsEngine(dir, options(null)).use { e ->
        check(e.sampleRate == 24000) { "It speaks at ${e.sampleRate} Hz instead of 24000." }
        val prompt = when {
            voiceFile == null -> e.encodeVoice(Audio(Random(1).let { r -> FloatArray(48_000) { 0.05f * r.nextFloat() } }, 24000))
            voiceFile.extension == "safetensors" -> VoicePrompt.load(voiceFile)
            else -> e.encodeVoice(voices.prepareReference(voices.readClip(voiceFile)))
        }
        var samples = 0
        var usable = true
        val token = PocketTtsEngine.CancelToken()
        e.conditionVoice(prompt).use { v ->
            e.synthesize("Pocket.", v, SynthesisParams(seed = 1), token) { pcm ->
                samples += pcm.size
                usable = usable && pcm.all { it.isFinite() }
                if (samples > 24000) token.cancel()
            }
        }
        check(usable && samples > 0) { "It makes no sound." }
        e.layerCount
    }

    /** Loads (or returns) the engine of [bundle]. Blocking: call off the main thread. */
    fun engine(bundle: String): PocketTtsEngine = load(bundle).engine

    /** Conditions (or returns the cached) voice [voiceId] for [bundle]. Blocking. */
    fun voice(bundle: String, voiceId: String): PocketTtsEngine.ConditionedVoice {
        val l = load(bundle)
        synchronized(lock) { l.voices[voiceId] }?.let { return it }
        synchronized(bundleLock(bundle)) {
            // Unloaded, and perhaps replaced by a newer version, while waiting.
            if (loadedOrNull(bundle) !== l) return voice(bundle, voiceId)
            synchronized(lock) { l.voices[voiceId] }?.let { return it }
            val eng = l.engine
            val prompt: VoicePrompt = when {
                voiceId.startsWith("b:") -> {
                    val key = voiceId.removePrefix("b:")
                    val f = voices.builtinFile(bundle, key)
                    when {
                        f.exists() -> VoicePrompt.load(f)
                        voices.builtinClip(bundle, key) != null -> voices.builtinClipPrompt(bundle, key, eng)
                        else -> error("Voice $key is not downloaded for $bundle")
                    }
                }
                voiceId.startsWith("c:") -> voices.customEmbedding(voiceId.removePrefix("c:"), bundle, eng)
                else -> error("Unknown voice $voiceId")
            }
            val t0 = System.nanoTime()
            val cv = eng.conditionVoice(prompt)
            Log.i(TAG, "Conditioned $voiceId for $bundle in ${(System.nanoTime() - t0) / 1_000_000} ms")
            synchronized(lock) { l.voices[voiceId] = cv }
            return cv
        }
    }

    /** Condition an ad-hoc prompt (previews while creating a voice). Caller must close it. */
    fun conditionTransient(bundle: String, prompt: VoicePrompt): PocketTtsEngine.ConditionedVoice =
        engine(bundle).conditionVoice(prompt)

    /** Drops the cached state of a voice in every loaded model, e.g. after it was deleted. */
    fun forgetVoice(voiceId: String) = synchronized(lock) {
        loaded.values.forEach { it.voices.remove(voiceId)?.close() }
    }

    /** The default voice the user set for [bundle]; for a newly added model, the one of another model of its language. */
    fun chosenVoice(bundle: String): String? {
        prefs.defaultVoice(bundle)?.let { return it }
        val others = models.installed().filter { it.id != bundle && prefs.defaultVoice(it.id) != null }
        return Catalog.bundle(bundle)?.locales.orEmpty().firstNotNullOfOrNull { l ->
            Catalog.preferred(others.filter { it.localeFor(l.language) != null }, prefs.bundleForLanguage(l.language), l.language)
        }?.let { prefs.defaultVoice(it.id) }
    }

    /** Picks the voice to use for [bundle]: [requested] if usable, else the default, else any. */
    fun resolveVoice(bundle: String, requested: String?): String? {
        if (requested != null && voices.exists(bundle, requested)) return requested
        chosenVoice(bundle)?.takeIf { voices.exists(bundle, it) }?.let { return it }
        val def = "b:" + Catalog.defaultVoiceFor(bundle)
        if (voices.exists(bundle, def)) return def
        return voices.voicesFor(bundle).firstOrNull()?.id
    }

    /** Starts a job, cancelling whatever was speaking before. */
    fun newJob(): PocketTtsEngine.CancelToken {
        val t = PocketTtsEngine.CancelToken()
        current?.cancel()
        background.interrupt()
        current = t
        return t
    }

    fun cancelCurrent() { current?.cancel() }

    fun synthesize(
        bundle: String,
        voiceId: String,
        text: String,
        params: SynthesisParams,
        token: PocketTtsEngine.CancelToken,
        onAudio: (FloatArray) -> Unit,
    ): SynthesisStats {
        return background.whileSpeaking {
            val v = voice(bundle, voiceId)
            if (token.isCancelled) SynthesisStats(0, 0, 0.0, -1, 0, true)
            else v.engine.synthesize(text, v, params, token, onAudio = onAudio)
        }
    }

    /**
     * Speaks [text] into a buffer, for making voices. Anything that speaks aloud, such as a screen reader
     * announcing the progress, goes first; the text is then started again. [withVoice] lends the voice
     * to speak with. Throws [java.util.concurrent.CancellationException] once [token] is cancelled.
     */
    fun render(
        text: String,
        params: SynthesisParams,
        token: PocketTtsEngine.CancelToken,
        withVoice: ((PocketTtsEngine.ConditionedVoice) -> Unit) -> Unit,
    ): Audio = background.run(token) { pass ->
        val parts = ArrayList<FloatArray>()
        withVoice { v -> v.engine.synthesize(text, v, params, pass) { parts.add(it) } }
        Audio(AudioOps.concat(parts), 24000)
    }

    /** Unloads one model, or all of them (settings changed, model deleted, memory pressure). */
    fun release(bundle: String? = null) {
        current?.cancel()
        val victims = synchronized(lock) {
            val keys = if (bundle == null) loaded.keys.toList() else listOfNotNull(bundle.takeIf { it in loaded })
            keys.map { loaded.remove(it)!! }
        }
        victims.forEach { closeLoaded(it) }
    }

    /** Runs [action] while [bundle] is unloaded and cannot be loaded. */
    fun whileUnloaded(bundle: String, action: () -> Unit) = synchronized(bundleLock(bundle)) {
        release(bundle)
        action()
    }

    private fun closeLoaded(l: Loaded) {
        synchronized(lock) { l.voices.values.toList().also { l.voices.clear() } }.forEach { it.close() }
        l.engine.close()
    }

    companion object {
        private const val TAG = "EngineManager"
        private const val MAX_VOICES = 3
        private const val MAX_ENGINES = 2
    }
}
