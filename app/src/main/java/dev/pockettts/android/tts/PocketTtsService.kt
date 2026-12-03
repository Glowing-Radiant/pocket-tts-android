package dev.pockettts.android.tts

import android.media.AudioFormat
import android.speech.tts.SynthesisCallback
import android.speech.tts.SynthesisRequest
import android.speech.tts.TextToSpeech
import android.speech.tts.TextToSpeechService
import android.speech.tts.Voice
import android.util.Log
import dev.pockettts.android.PocketApp
import dev.pockettts.android.data.BundleSpec
import dev.pockettts.android.data.Catalog
import dev.pockettts.core.PocketTtsEngine
import dev.pockettts.core.SpeechRateProcessor
import dev.pockettts.core.SynthesisParams
import dev.pockettts.core.Wav
import java.util.Locale
import kotlin.concurrent.thread

/**
 * The Android text-to-speech engine. Screen readers (TalkBack, Jieshuo, Commentary...), e-book
 * readers and any app using [TextToSpeech] reach Pocket TTS through this service.
 */
class PocketTtsService : TextToSpeechService() {
    private val app get() = application as PocketApp
    @Volatile private var job: PocketTtsEngine.CancelToken? = null
    @Volatile private var language = arrayOf("eng", "USA", "")

    override fun onCreate() {
        super.onCreate()
        // Warm up the model for the device language so the first utterance is quick.
        val loc = Locale.getDefault()
        thread(name = "pocket-tts-warmup", isDaemon = true) {
            runCatching {
                val b = bundleFor(loc.isO3Language) ?: app.models.installed().firstOrNull()?.id ?: return@thread
                val v = app.engines.resolveVoice(b, null) ?: return@thread
                app.engines.voice(b, v)
            }.onFailure { Log.w(TAG, "warm-up failed", it) }
        }
    }

    // ------------------------------------------------------------------ languages

    /** The installed model for an ISO 639-2 language code, honouring the user's choice. */
    private fun bundleFor(iso3Lang: String?): String? {
        if (iso3Lang.isNullOrEmpty()) return null
        val installed = app.models.installed().filter { safeIso3(it.locale) == iso3Lang.lowercase() }
        if (installed.isEmpty()) return null
        val lang2 = installed.first().locale.language
        app.prefs.bundleForLanguage(lang2)?.let { pref -> installed.firstOrNull { it.id == pref }?.let { return it.id } }
        return installed.minByOrNull { it.layers }!!.id
    }

    private fun safeIso3(l: Locale) = runCatching { l.isO3Language }.getOrDefault("")
    private fun safeIso3Country(l: Locale) = runCatching { l.isO3Country }.getOrDefault("")

    private fun availability(lang: String?, country: String?): Int {
        val bundle = bundleFor(lang)
        if (bundle == null) {
            val known = Catalog.bundles.any { safeIso3(it.locale) == lang?.lowercase() }
            return if (known) TextToSpeech.LANG_MISSING_DATA else TextToSpeech.LANG_NOT_SUPPORTED
        }
        val spec = Catalog.bundle(bundle)!!
        return if (!country.isNullOrEmpty() && safeIso3Country(spec.locale).equals(country, true)) TextToSpeech.LANG_COUNTRY_AVAILABLE
        else TextToSpeech.LANG_AVAILABLE
    }

    override fun onIsLanguageAvailable(lang: String?, country: String?, variant: String?): Int = availability(lang, country)

    override fun onGetLanguage(): Array<String> = language

    override fun onLoadLanguage(lang: String?, country: String?, variant: String?): Int {
        val r = availability(lang, country)
        if (r >= TextToSpeech.LANG_AVAILABLE) {
            language = arrayOf(lang ?: "", country ?: "", variant ?: "")
            bundleFor(lang)?.let { b -> warm(b, app.engines.resolveVoice(b, null)) }
        }
        return r
    }

    // ------------------------------------------------------------------ voices

    private fun voiceName(bundle: String, voiceId: String) = "pocket-$bundle-${voiceId.replaceFirst(':', '-')}"

    private fun parseVoiceName(name: String?): Pair<String, String>? {
        if (name == null || !name.startsWith("pocket-")) return null
        val rest = name.removePrefix("pocket-")
        val spec = Catalog.bundles.sortedByDescending { it.id.length }.firstOrNull { rest.startsWith(it.id + "-") } ?: return null
        val v = rest.removePrefix(spec.id + "-").replaceFirst('-', ':')
        return spec.id to v
    }

    private fun toVoice(spec: BundleSpec, voiceId: String) = Voice(
        voiceName(spec.id, voiceId), spec.locale, Voice.QUALITY_VERY_HIGH, Voice.LATENCY_NORMAL, false,
        setOf("pocket-tts", if (voiceId.startsWith("c:")) "custom" else "builtin"),
    )

    override fun onGetVoices(): List<Voice> = app.models.installed().flatMap { spec ->
        app.voices.voicesFor(spec.id).map { toVoice(spec, it.id) }
    }

    override fun onIsValidVoiceName(voiceName: String?): Int {
        val (b, v) = parseVoiceName(voiceName) ?: return TextToSpeech.ERROR
        return if (app.models.isInstalled(b) && app.voices.exists(b, v)) TextToSpeech.SUCCESS else TextToSpeech.ERROR
    }

    override fun onLoadVoice(voiceName: String?): Int {
        val (b, v) = parseVoiceName(voiceName) ?: return TextToSpeech.ERROR
        if (!app.models.isInstalled(b) || !app.voices.exists(b, v)) return TextToSpeech.ERROR
        warm(b, v)
        return TextToSpeech.SUCCESS
    }

    override fun onGetDefaultVoiceNameFor(lang: String?, country: String?, variant: String?): String? {
        val b = bundleFor(lang) ?: return null
        val v = app.engines.resolveVoice(b, null) ?: return null
        return voiceName(b, v)
    }

    private fun warm(bundle: String, voice: String?) {
        if (voice == null) return
        thread(name = "pocket-tts-load", isDaemon = true) {
            runCatching { app.engines.voice(bundle, voice) }.onFailure { Log.w(TAG, "load failed", it) }
        }
    }

    // ------------------------------------------------------------------ synthesis

    override fun onStop() {
        job?.cancel()
    }

    override fun onSynthesizeText(request: SynthesisRequest, callback: SynthesisCallback) {
        val text = (request.charSequenceText ?: request.text ?: "").toString()
        val requested = parseVoiceName(request.voiceName)?.takeIf { app.models.isInstalled(it.first) }
        val bundle = requested?.first ?: bundleFor(request.language) ?: bundleFor(language[0])
            ?: app.models.installed().firstOrNull()?.id
        if (bundle == null) {
            callback.error(TextToSpeech.ERROR_NOT_INSTALLED_YET)
            return
        }
        val voice = app.engines.resolveVoice(bundle, requested?.second)
        if (voice == null) {
            callback.error(TextToSpeech.ERROR_NOT_INSTALLED_YET)
            return
        }
        val token = app.engines.newJob()
        job = token
        if (callback.start(24000, AudioFormat.ENCODING_PCM_16BIT, 1) != TextToSpeech.SUCCESS) return
        if (text.isBlank()) { callback.done(); return }

        val prefs = app.prefs
        val processor = SpeechRateProcessor(24000).apply {
            speed = (request.speechRate / 100f) * prefs.systemRateScale
            pitch = request.pitch / 100f
        }
        val params = SynthesisParams(
            temperature = prefs.systemTemperature,
            seed = if (prefs.systemDeterministic) text.hashCode().toLong() else null,
            playbackRate = processor.speed,
        )
        val maxBuf = callback.maxBufferSize
        fun send(pcm: FloatArray) {
            if (pcm.isEmpty() || token.isCancelled) return
            val bytes = Wav.toPcm16(pcm)
            var off = 0
            while (off < bytes.size) {
                val n = minOf(maxBuf, bytes.size - off)
                if (callback.audioAvailable(bytes, off, n) != TextToSpeech.SUCCESS) { token.cancel(); return }
                off += n
            }
        }
        try {
            val stats = app.engines.synthesize(bundle, voice, text, params, token) { send(processor.process(it)) }
            send(processor.flush())
            if (Log.isLoggable(TAG, Log.DEBUG)) Log.d(TAG, "'${text.take(40)}' $stats")
            if (!token.isCancelled) callback.done()
        } catch (t: Throwable) {
            Log.e(TAG, "synthesis failed", t)
            if (!token.isCancelled) callback.error(TextToSpeech.ERROR_SYNTHESIS)
        }
    }

    companion object { private const val TAG = "PocketTtsService" }
}
