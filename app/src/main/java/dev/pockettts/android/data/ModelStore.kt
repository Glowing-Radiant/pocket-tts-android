package dev.pockettts.android.data

import android.util.Log
import dev.pockettts.core.BundleConfig
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import java.io.File
import java.util.concurrent.atomic.AtomicLong

sealed class BundleStatus {
    object NotInstalled : BundleStatus()
    data class Downloading(val done: Long, val total: Long, val file: String) : BundleStatus() {
        val fraction: Float get() = if (total > 0) (done.toFloat() / total).coerceIn(0f, 1f) else 0f
    }
    object Installed : BundleStatus()
    data class Failed(val message: String) : BundleStatus()
}

/** Installed language models under `models/<bundle>/` in boot storage (see [AppStorage]). */
class ModelStore(
    private val storage: AppStorage,
    private val scope: CoroutineScope,
    /** The voice id the user already chose for a model, or for another one of its language. */
    private val chosenVoice: (String) -> String? = { null },
    private val voices: () -> VoiceStore,
) {
    private val jobs = HashMap<String, Job>()
    private val _status = MutableStateFlow(Catalog.bundles.associate { it.id to statusOnDisk(it.id) })
    val status: StateFlow<Map<String, BundleStatus>> = _status

    private fun path(bundle: String) = "models/$bundle"
    private fun markerPath(bundle: String) = "${path(bundle)}/$MARKER"

    /** The folder of an installed model, or where a new download goes. */
    fun dir(bundle: String): File {
        val marker = storage.locate(markerPath(bundle))
        return if (marker.exists()) marker.parentFile!! else storage.boot(path(bundle))
    }

    private fun statusOnDisk(bundle: String): BundleStatus =
        if (isInstalled(bundle)) BundleStatus.Installed else BundleStatus.NotInstalled

    fun isInstalled(bundle: String) = storage.locate(markerPath(bundle)).exists()

    /** Re-reads what is installed, after private storage became readable. */
    fun refresh() = _status.update { old ->
        old.mapValues { (id, s) -> if (s is BundleStatus.Downloading) s else statusOnDisk(id) }
    }

    /** Moves models of an install from before 0.2 to boot storage. Blocking; needs private storage. */
    fun migrate() {
        for (spec in Catalog.bundles) {
            val p = path(spec.id)
            if (!storage.private(p).exists()) continue
            when {
                storage.boot(markerPath(spec.id)).exists() -> storage.dropCopied(p)
                storage.private(markerPath(spec.id)).exists() ->
                    if (storage.copyToBoot(p)) Log.i(TAG, "Copied ${spec.id} to boot storage")
                    else Log.w(TAG, "${spec.id} stays in private storage for now")
                else -> storage.private(p).deleteRecursively() // an unfinished download
            }
        }
    }

    fun installed(): List<BundleSpec> = Catalog.bundles.filter { isInstalled(it.id) }

    fun sizeOnDisk(bundle: String): Long = dir(bundle).walkTopDown().filter { it.isFile }.sumOf { it.length() }

    fun config(bundle: String): BundleConfig? = File(dir(bundle), "bundle.json").takeIf { it.exists() }?.let { BundleConfig.load(it) }

    private fun set(bundle: String, s: BundleStatus) = _status.update { it + (bundle to s) }

    fun download(bundle: String) {
        if (jobs[bundle]?.isActive == true || isInstalled(bundle)) return
        val spec = Catalog.bundle(bundle) ?: return
        jobs[bundle] = scope.launch(Dispatchers.IO) {
            try {
                set(bundle, BundleStatus.Downloading(0, 0, "Preparing"))
                val sizes = runCatching { remoteSizes(spec) }.getOrDefault(emptyMap())
                val dir = dir(bundle).apply { mkdirs() }
                // bundle.json first: it names the tokenizer and the optional BOS embedding.
                Downloader.download(spec.source.url("bundle.json"), File(dir, "bundle.json")) {}
                val cfg = BundleConfig.load(File(dir, "bundle.json"))
                val files = (spec.files.filter { it != "bundle.json" && it != "tokenizer.model" && it != "bos_before_voice.npy" } +
                    listOfNotNull(cfg.tokenizerFile, cfg.bosBeforeVoiceFile?.takeIf { cfg.insertBosBeforeVoice })).distinct()
                val total = files.sumOf { sizes[it] ?: 0L }
                val done = AtomicLong(files.filter { File(dir, it).exists() }.sumOf { File(dir, it).length() })
                for (f in files) {
                    Downloader.download(spec.source.url(f), File(dir, f)) { n ->
                        set(bundle, BundleStatus.Downloading(done.addAndGet(n), total, f))
                    }
                }
                spec.overrides?.let { File(dir, BundleConfig.OVERRIDES_FILE).writeText(it) }
                // A ready-made voice so the model is usable right away, and the one the user is used to.
                val chosen = chosenVoice(bundle)?.takeIf { it.startsWith("b:") }?.removePrefix("b:")?.takeIf { spec.voice(it) != null }
                for (v in listOfNotNull(spec.defaultVoice, chosen).distinct()) {
                    runCatching { voices().downloadBuiltin(bundle, v) }.onFailure { Log.w(TAG, "voice $v download failed", it) }
                }
                File(dir, MARKER).writeText(System.currentTimeMillis().toString())
                set(bundle, BundleStatus.Installed)
            } catch (c: kotlinx.coroutines.CancellationException) {
                set(bundle, BundleStatus.NotInstalled)
                throw c
            } catch (t: Throwable) {
                Log.e(TAG, "download $bundle failed", t)
                set(bundle, BundleStatus.Failed(t.message ?: t.javaClass.simpleName))
            }
        }
    }

    fun cancel(bundle: String) {
        jobs.remove(bundle)?.cancel()
    }

    fun delete(bundle: String) {
        cancel(bundle)
        storage.delete(path(bundle))
        set(bundle, BundleStatus.NotInstalled)
    }

    private fun remoteSizes(spec: BundleSpec): Map<String, Long> {
        val arr = Json.parseToJsonElement(Downloader.fetchText(spec.source.treeUrl())).jsonArray
        return arr.associate { e ->
            val o = e.jsonObject
            o["path"]!!.jsonPrimitive.content.substringAfterLast('/') to (o["size"]?.jsonPrimitive?.long ?: 0L)
        }
    }

    companion object {
        private const val TAG = "ModelStore"
        private const val MARKER = ".complete"
    }
}
