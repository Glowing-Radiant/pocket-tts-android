package dev.pockettts.android.ui

import dev.pockettts.android.PocketApp
import dev.pockettts.android.audio.PcmPlayer
import dev.pockettts.android.data.Catalog
import dev.pockettts.android.data.Downloader
import dev.pockettts.android.data.VoiceOrigin
import dev.pockettts.core.Audio
import dev.pockettts.core.AudioOps
import dev.pockettts.core.PocketTtsEngine
import dev.pockettts.core.SynthesisParams
import dev.pockettts.core.VoicePrompt
import dev.pockettts.core.Wav
import java.io.File

/** A voice that exists only in memory until the user saves it. */
class VoiceDraft(
    val bundle: String,
    /** The clip the voice is defined by (saved as reference.wav). */
    val reference: Audio,
    val embedding: VoicePrompt.Embedding,
    val origin: VoiceOrigin,
    val note: String,
)

/**
 * The voice creation toolbox. All calls block (run them off the main thread) and share the
 * engine with the TTS service, which pre-empts them when a screen reader speaks.
 */
class VoiceLab(private val app: PocketApp) {
    private val engines get() = app.engines

    /** Clone: any recording -> speaker embedding. */
    fun clone(bundle: String, audio: Audio, origin: VoiceOrigin, note: String = ""): VoiceDraft {
        val ref = app.voices.prepareReference(audio)
        require(ref.durationSec >= 2.0) { "Need at least 2 seconds of speech (got ${"%.1f".format(ref.durationSec)} s)." }
        val emb = engines.engine(bundle).encodeVoice(ref)
        return VoiceDraft(bundle, ref, emb, origin, note)
    }

    /** Downloads one of Kyutai's public source clips and clones it. */
    fun cloneFromLibrary(bundle: String, key: String): VoiceDraft {
        val v = Catalog.builtin(key) ?: error("Unknown voice $key")
        val path = v.origin ?: error("${v.label} has no public source clip")
        val f = File(app.cacheDir, "clips/${path.replace('/', '_')}")
        if (!f.exists()) kotlinx.coroutines.runBlocking { Downloader.download(Catalog.clipUrl(path), f) {} }
        return clone(bundle, Wav.read(f), VoiceOrigin.LIBRARY, "from ${v.label}")
    }

    /** Has a voice read the reference text (a few seconds of varied speech). */
    fun render(bundle: String, voiceId: String, temperature: Float, seed: Long, token: PocketTtsEngine.CancelToken): Audio {
        val parts = ArrayList<FloatArray>()
        engines.synthesize(bundle, voiceId, Catalog.referenceText(bundle), SynthesisParams(temperature = temperature, seed = seed, playbackRate = OFFLINE), token) { parts.add(it) }
        return Audio(AudioOps.concat(parts), 24000)
    }

    /**
     * Remix: the base voice reads a reference text with extra sampling variation, the result is
     * "tape" pitch-shifted (which also moves formants: a smaller or larger speaker), then cloned.
     */
    fun remix(bundle: String, baseVoice: String, semitones: Float, variation: Float, seed: Long, token: PocketTtsEngine.CancelToken): VoiceDraft {
        val spoken = render(bundle, baseVoice, variation, seed, token)
        check(!token.isCancelled) { "Cancelled" }
        val shifted = Audio(AudioOps.tapeShift(spoken.samples, 24000, semitones), 24000)
        val name = app.voices.displayName(baseVoice)
        return clone(bundle, shifted, VoiceOrigin.REMIX, "from $name, ${"%+.1f".format(semitones)} st").let {
            VoiceDraft(it.bundle, it.reference, it.embedding, VoiceOrigin.REMIX, it.note)
        }
    }

    /**
     * Blend: both voices read the same text, their embeddings are aligned frame by frame and
     * interpolated. The blended voice then reads the text once more; that clip becomes the new
     * voice's reference so it can be re-cloned by other language models.
     */
    fun blend(bundle: String, a: String, b: String, weightOfB: Float, seed: Long, token: PocketTtsEngine.CancelToken): VoiceDraft {
        val eng = engines.engine(bundle)
        val ea = eng.encodeVoice(render(bundle, a, 0.3f, seed, token))
        check(!token.isCancelled) { "Cancelled" }
        val eb = eng.encodeVoice(render(bundle, b, 0.3f, seed, token))
        check(!token.isCancelled) { "Cancelled" }
        val mixed = VoicePrompt.Embedding.blend(ea, eb, weightOfB)
        val spoken = engines.conditionTransient(bundle, mixed).use { cv ->
            val parts = ArrayList<FloatArray>()
            eng.synthesize(Catalog.referenceText(bundle), cv, SynthesisParams(seed = seed, playbackRate = OFFLINE), token, onAudio = { parts.add(it) })
            Audio(AudioOps.concat(parts), 24000)
        }
        val note = "${app.voices.displayName(a)} ${(100 - weightOfB * 100).toInt()}% + ${app.voices.displayName(b)} ${(weightOfB * 100).toInt()}%"
        return VoiceDraft(bundle, app.voices.prepareReference(spoken), mixed, VoiceOrigin.BLEND, note)
    }

    /** Speaks [text] with a draft voice, streaming to the speaker. */
    fun preview(draft: VoiceDraft, text: String, token: PocketTtsEngine.CancelToken) {
        val eng = engines.engine(draft.bundle)
        engines.conditionTransient(draft.bundle, draft.embedding).use { cv ->
            val p = PcmPlayer()
            try {
                eng.synthesize(text, cv, SynthesisParams(), token, onAudio = { p.write(it) })
                if (!token.isCancelled) p.drain()
            } finally {
                p.stop()
            }
        }
    }

    /** Speaks with a saved voice. */
    fun previewSaved(bundle: String, voiceId: String, text: String, token: PocketTtsEngine.CancelToken) {
        val p = PcmPlayer()
        try {
            engines.synthesize(bundle, voiceId, text, SynthesisParams(), token) { p.write(it) }
            if (!token.isCancelled) p.drain()
        } finally {
            p.stop()
        }
    }

    private companion object {
        /** Rendering to a buffer, not a speaker: let the decoder use its largest batches. */
        const val OFFLINE = 0.1f
    }

    fun save(draft: VoiceDraft, name: String, consent: Boolean): String =
        app.voices.createCustom(name, draft.origin, draft.note, draft.reference, consent, draft.bundle, draft.embedding)
}
