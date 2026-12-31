package dev.pockettts.android

import android.app.Application
import android.content.BroadcastReceiver
import android.content.ComponentCallbacks2
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.util.Log
import androidx.core.content.ContextCompat
import dev.pockettts.android.data.AppStorage
import dev.pockettts.android.data.BundleStatus
import dev.pockettts.android.data.ModelImporter
import dev.pockettts.android.data.ModelStore
import dev.pockettts.android.data.Prefs
import dev.pockettts.android.data.SystemVoices
import dev.pockettts.android.data.Updater
import dev.pockettts.android.data.VoiceStore
import dev.pockettts.android.engine.EngineManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Process-wide singletons shared by the TTS service and the UI.
 *
 * After a reboot the TTS service may start this process before the first unlock (see
 * [AppStorage]). Nothing here may touch private storage until [onUnlocked].
 */
class PocketApp : Application() {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    lateinit var storage: AppStorage
        private set
    lateinit var prefs: Prefs
        private set
    lateinit var voices: VoiceStore
        private set
    lateinit var models: ModelStore
        private set
    lateinit var engines: EngineManager
        private set
    lateinit var systemVoices: SystemVoices
        private set
    lateinit var modelImporter: ModelImporter
        private set
    lateinit var updater: Updater
        private set
    private val unlockHandled = AtomicBoolean()

    override fun onCreate() {
        super.onCreate()
        instance = this
        storage = AppStorage(this)
        prefs = Prefs(this)
        voices = VoiceStore(this, storage)
        models = ModelStore(storage, scope, { engines.chosenVoice(it) }, { b, action -> engines.whileUnloaded(b, action) }) { voices }
        engines = EngineManager(models, voices, prefs)
        systemVoices = SystemVoices(models, voices, prefs::bundleForLanguage)
        modelImporter = ModelImporter(this, storage, models, voices, engines)
        updater = Updater(packageManager.getPackageInfo(packageName, 0).versionName.orEmpty(), scope) { File(cacheDir, "updates") }
        if (!storage.isUnlocked) {
            Log.i(TAG, "Started before the first unlock")
            ContextCompat.registerReceiver(this, object : BroadcastReceiver() {
                override fun onReceive(context: Context, intent: Intent) {
                    unregisterReceiver(this)
                    onUnlocked()
                }
            }, IntentFilter(Intent.ACTION_USER_UNLOCKED), ContextCompat.RECEIVER_NOT_EXPORTED)
        }
        // Checked after registering, so an unlock in between is not missed.
        if (storage.isUnlocked) onUnlocked()
    }

    /** Private storage just became readable (right away on a normal start). */
    private fun onUnlocked() {
        if (!unlockHandled.compareAndSet(false, true)) return
        prefs.adoptPrivate()
        models.refresh()
        voices.refresh()
        scope.launch(Dispatchers.IO) {
            runCatching {
                models.migrate()
                voices.migrate()
            }.onFailure { Log.w(TAG, "Moving files to boot storage failed", it) }
            // Only which models are installed matters, not every tick of a download's progress.
            val installed = models.status.map { s -> s.filterValues { it is BundleStatus.Installed }.keys }.distinctUntilChanged()
            combine(prefs.changes, voices.revision, installed) { _, _, _ -> }
                .collectLatest { prepareBootVoices() }
        }
    }

    /** Keeps the voice print of every model's default custom voice where the first lock screen can use it. */
    private fun prepareBootVoices() {
        runCatching {
            val defaults = models.installed().mapNotNull { m -> engines.resolveVoice(m.id, null)?.let { m.id to it } }.toMap()
            val missing = voices.syncBootVoices(defaults)
            for ((bundle, voice) in missing) engines.voice(bundle, voice) // computes and saves the voice print
            if (missing.isNotEmpty()) voices.syncBootVoices(defaults)
        }.onFailure { Log.w(TAG, "Preparing lock screen voices failed", it) }
    }

    @Suppress("DEPRECATION")
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        // Only drop the model when the system is really short; reloading costs ~1 s.
        if (level >= ComponentCallbacks2.TRIM_MEMORY_COMPLETE) engines.release()
    }

    companion object {
        private const val TAG = "PocketApp"
        lateinit var instance: PocketApp
            private set
    }
}
