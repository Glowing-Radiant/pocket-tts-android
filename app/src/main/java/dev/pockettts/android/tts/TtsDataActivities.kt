package dev.pockettts.android.tts

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.speech.tts.TextToSpeech
import dev.pockettts.android.PocketApp
import dev.pockettts.android.data.Catalog
import java.util.Locale

/** Answers the system's CHECK_TTS_DATA query: which languages are installed. */
class CheckVoiceDataActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val models = (application as PocketApp).models
        val available = ArrayList<String>()
        val unavailable = ArrayList<String>()
        for (spec in Catalog.bundles) {
            val tag = runCatching { "${spec.locale.isO3Language}-${spec.locale.isO3Country}" }.getOrNull() ?: continue
            if (models.isInstalled(spec.id)) { if (tag !in available) available.add(tag) }
            else if (tag !in unavailable) unavailable.add(tag)
        }
        unavailable.removeAll(available.toSet())
        val result = Intent()
            .putStringArrayListExtra(TextToSpeech.Engine.EXTRA_AVAILABLE_VOICES, available)
            .putStringArrayListExtra(TextToSpeech.Engine.EXTRA_UNAVAILABLE_VOICES, unavailable)
        setResult(if (available.isEmpty()) TextToSpeech.Engine.CHECK_VOICE_DATA_FAIL else TextToSpeech.Engine.CHECK_VOICE_DATA_PASS, result)
        finish()
    }
}

/** Supplies the sentence Settings plays for "Listen to an example". */
class GetSampleTextActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val lang = intent?.getStringExtra("language")
        val spec = Catalog.bundles.firstOrNull { runCatching { it.locale.isO3Language }.getOrNull() == lang }
        val text = Catalog.sampleText(spec?.id ?: "english")
        setResult(TextToSpeech.LANG_AVAILABLE, Intent().putExtra(TextToSpeech.Engine.EXTRA_SAMPLE_TEXT, text))
        finish()
    }

    @Suppress("unused")
    private fun localeOf(tag: String) = Locale.forLanguageTag(tag)
}
