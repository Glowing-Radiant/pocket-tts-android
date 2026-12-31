package dev.pockettts.android.data

import android.content.Context
import androidx.core.content.edit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Settings shared by the companion app and the system TTS service (same process). They live in
 * boot storage (see [AppStorage]) so they apply before the first unlock too.
 */
class Prefs(private val context: Context) {
    private val bootContext = context.createDeviceProtectedStorageContext()
    @Volatile private var sp = open()
    private val _changes = MutableStateFlow(0)
    /** Bumps whenever a setting changes, so UI can recompute derived state. */
    val changes: StateFlow<Int> = _changes

    private fun bump() { _changes.value++ }

    private fun open() = bootContext.getSharedPreferences(NAME, Context.MODE_PRIVATE)

    /** Takes over the settings of an install from before 0.2. Call once private storage is readable. */
    fun adoptPrivate() {
        bootContext.moveSharedPreferencesFrom(context, NAME)
        sp = open()
        bump()
    }

    /** Model used for a language (ISO 639 code, e.g. "en") by the system engine. */
    fun bundleForLanguage(lang: String): String? = sp.getString("bundle_$lang", null)
    fun setBundleForLanguage(lang: String, bundle: String) { sp.edit { putString("bundle_$lang", bundle) }; bump() }

    /** Voice the system engine uses for a model unless an app asks for a specific voice. */
    fun defaultVoice(bundle: String): String? = sp.getString("voice_$bundle", null)
    fun setDefaultVoice(bundle: String, voiceId: String) { sp.edit { putString("voice_$bundle", voiceId) }; bump() }

    var playgroundBundle: String?
        get() = sp.getString("pg_bundle", null)
        set(v) { sp.edit { putString("pg_bundle", v) }; bump() }

    var playgroundVoice: String?
        get() = sp.getString("pg_voice", null)
        set(v) { sp.edit { putString("pg_voice", v) }; bump() }

    /** Multiplies the rate requested by TalkBack & co. */
    var systemRateScale: Float
        get() = sp.getFloat("sys_rate", 1f)
        set(v) { sp.edit { putFloat("sys_rate", v) }; bump() }

    var systemTemperature: Float
        get() = sp.getFloat("sys_temp", 0.3f)
        set(v) { sp.edit { putFloat("sys_temp", v) }; bump() }

    /** Fixed seed makes the system voice say the same text the same way every time. */
    var systemDeterministic: Boolean
        get() = sp.getBoolean("sys_det", true)
        set(v) { sp.edit { putBoolean("sys_det", v) }; bump() }

    var lmThreads: Int
        get() = sp.getInt("lm_threads", 4)
        set(v) { sp.edit { putInt("lm_threads", v) }; bump() }

    var int8Decoder: Boolean
        get() = sp.getBoolean("int8_decoder", false)
        set(v) { sp.edit { putBoolean("int8_decoder", v) }; bump() }

    var cloningConsentAccepted: Boolean
        get() = sp.getBoolean("consent", false)
        set(v) { sp.edit { putBoolean("consent", v) }; bump() }

    /** Look for a new version of the app whenever it is opened. */
    var checkForUpdates: Boolean
        get() = sp.getBoolean("check_updates", true)
        set(v) { sp.edit { putBoolean("check_updates", v) }; bump() }

    /** Version the user does not want to be told about again when the app opens. */
    var skippedUpdate: String?
        get() = sp.getString("skipped_update", null)
        set(v) { sp.edit { putString("skipped_update", v) }; bump() }

    private companion object { const val NAME = "pocket_tts" }
}
