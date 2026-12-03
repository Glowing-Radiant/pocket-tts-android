package dev.pockettts.android

import android.app.Application
import android.content.ComponentCallbacks2
import dev.pockettts.android.data.ModelStore
import dev.pockettts.android.data.Prefs
import dev.pockettts.android.data.VoiceStore
import dev.pockettts.android.engine.EngineManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

/** Process-wide singletons shared by the TTS service and the UI. */
class PocketApp : Application() {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    lateinit var prefs: Prefs
        private set
    lateinit var voices: VoiceStore
        private set
    lateinit var models: ModelStore
        private set
    lateinit var engines: EngineManager
        private set

    override fun onCreate() {
        super.onCreate()
        instance = this
        prefs = Prefs(this)
        voices = VoiceStore(this)
        models = ModelStore(this, scope) { voices }
        engines = EngineManager(models, voices, prefs)
    }

    @Suppress("DEPRECATION")
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        // Only drop the model when the system is really short; reloading costs ~1 s.
        if (level >= ComponentCallbacks2.TRIM_MEMORY_COMPLETE) engines.release()
    }

    companion object {
        lateinit var instance: PocketApp
            private set
    }
}
