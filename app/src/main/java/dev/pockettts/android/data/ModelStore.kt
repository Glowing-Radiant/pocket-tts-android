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
import java.io.IOException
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
    /** Runs the action while the model is not in memory. */
    private val whileUnloaded: (String, () -> Unit) -> Unit = { _, action -> action() },
    private val voices: () -> VoiceStore,
) {
    private val jobs = HashMap<String, Job>()
    private val _status = MutableStateFlow(emptyMap<String, BundleStatus>())
    val status: StateFlow<Map<String, BundleStatus>> = _status

    /**
     * Installed models with a newer version: [BundleStatus.NotInstalled] while it is only offered.
     * The old version speaks until the new one is complete.
     */
    private val _updates: MutableStateFlow<Map<String, BundleStatus>>
    val updates: StateFlow<Map<String, BundleStatus>> get() = _updates

    init {
        storage.delete(IMPORTING) // left over if the app was stopped while importing
        Catalog.imported = storage.boot("models").listFiles().orEmpty()
            .filter { it.name.startsWith(ImportedModel.PREFIX) && File(it, MARKER).exists() }.sortedBy { it.lastModified() }
            .mapNotNull { ImportedModel.load(it)?.toSpec() }
        storage.boot(VoiceStore.BUILTIN).listFiles().orEmpty() // the same for voices
            .filter { it.name.startsWith(ImportedModel.PREFIX) && !File(storage.boot("models"), it.name).exists() }.forEach { it.deleteRecursively() }
        for (spec in Catalog.bundles) finishUpdate(spec)
        _status.value = Catalog.bundles.associate { it.id to statusOnDisk(it.id) }
        _updates = MutableStateFlow(offers())
    }

    private fun offers(): Map<String, BundleStatus> =
        installed().filter { installedVersion(storage, it.id) < it.version }.associate { it.id to BundleStatus.NotInstalled }

    /** Completes an update that was downloaded but not put in place, because the app was stopped. */
    private fun finishUpdate(spec: BundleSpec) {
        val new = updatePath(spec.id)
        runCatching {
            if (storage.boot("$new/$MARKER").exists()) storage.replace(path(spec.id), new)
            else if (storage.boot(path(spec.id)).exists()) storage.delete("$new.old")
        }.onFailure { Log.w(TAG, "Could not finish the update of ${spec.id}", it) }
    }

    /** The folder of an installed model, or where a new download goes. */
    fun dir(bundle: String): File {
        val marker = storage.locate(markerPath(bundle))
        return if (marker.exists()) marker.parentFile!! else storage.boot(path(bundle))
    }

    private fun statusOnDisk(bundle: String): BundleStatus =
        if (isInstalled(bundle)) BundleStatus.Installed else BundleStatus.NotInstalled

    fun isInstalled(bundle: String) = storage.locate(markerPath(bundle)).exists()

    /** Re-reads what is installed, after private storage became readable. */
    fun refresh() {
        _status.update { old -> old.mapValues { (id, s) -> if (s is BundleStatus.Downloading) s else statusOnDisk(id) } }
        _updates.update { old -> offers() + old.filterValues { it is BundleStatus.Downloading } }
    }

    /** Moves models of an install from before 0.2 to boot storage. Blocking; needs private storage. */
    fun migrate() {
        for (spec in Catalog.bundles) {
            val p = path(spec.id)
            if (!storage.private(p).exists()) continue
            when {
                storage.boot(markerPath(spec.id)).exists() ->
                    // What is left of a version that was replaced before the first unlock is not a copy.
                    if (!storage.dropCopied(p) && installedVersion(storage, spec.id) > 1) storage.private(p).deleteRecursively()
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
                val dir = dir(bundle)
                fetch(spec, dir) { set(bundle, it) }
                // A ready-made voice so the model is usable right away, and the one the user is used to.
                val chosen = chosenVoice(bundle)?.takeIf { it.startsWith("b:") }?.removePrefix("b:")?.takeIf { spec.voice(it) != null }
                for (v in listOfNotNull(spec.defaultVoice, chosen).distinct()) {
                    runCatching { voices().downloadBuiltin(bundle, v) }.onFailure { Log.w(TAG, "voice $v download failed", it) }
                }
                complete(spec, dir)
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

    /** Downloads the newer version of an installed model next to it, then swaps them. */
    fun update(bundle: String) {
        if (jobs[bundle]?.isActive == true || bundle !in updates.value) return
        val spec = Catalog.bundle(bundle) ?: return
        jobs[bundle] = scope.launch(Dispatchers.IO) {
            fun report(s: BundleStatus) = _updates.update { it + (bundle to s) }
            try {
                val dir = storage.boot(updatePath(bundle))
                fetch(spec, dir, ::report)
                complete(spec, dir)
                whileUnloaded(bundle) { storage.replace(path(bundle), updatePath(bundle)) }
                _updates.update { it - bundle }
                voices().refresh() // custom voices need a new voice print
            } catch (c: kotlinx.coroutines.CancellationException) {
                if (isInstalled(bundle)) report(BundleStatus.NotInstalled)
                throw c
            } catch (t: Throwable) {
                Log.e(TAG, "update $bundle failed", t)
                // Not if the model was deleted in the meantime.
                if (isInstalled(bundle)) report(BundleStatus.Failed(t.message ?: t.javaClass.simpleName))
            }
        }
    }

    /** Downloads what is missing of [spec] into [dir]. */
    private suspend fun fetch(spec: BundleSpec, dir: File, report: (BundleStatus) -> Unit) {
        report(BundleStatus.Downloading(0, 0, "Preparing"))
        val sizes = runCatching { remoteSizes(spec) }.getOrDefault(emptyMap())
        // Never continue a download that was started from another source.
        val source = File(dir, SOURCE)
        val from = source.takeIf { it.exists() }?.readText()
        if (if (from == null) spec.version > 1 else from != spec.source.url("")) dir.deleteRecursively()
        dir.mkdirs()
        source.writeText(spec.source.url(""))
        // bundle.json first: it names the tokenizer and the optional BOS embedding.
        Downloader.download(spec.source.url("bundle.json"), File(dir, "bundle.json")) {}
        val cfg = BundleConfig.load(File(dir, "bundle.json"))
        val files = (spec.files.filter { it != "bundle.json" && it != "tokenizer.model" && it != "bos_before_voice.npy" } +
            listOfNotNull(cfg.tokenizerFile, cfg.bosBeforeVoiceFile?.takeIf { cfg.insertBosBeforeVoice })).distinct()
        val total = files.sumOf { sizes[it] ?: 0L }
        val done = AtomicLong(files.filter { File(dir, it).exists() }.sumOf { File(dir, it).length() })
        for (f in files) {
            Downloader.download(spec.source.url(f), File(dir, f)) { n -> report(BundleStatus.Downloading(done.addAndGet(n), total, f)) }
        }
        spec.overrides?.let { File(dir, BundleConfig.OVERRIDES_FILE).writeText(it) }
    }

    private fun complete(spec: BundleSpec, dir: File) = File(dir, MARKER).writeText("${System.currentTimeMillis()}\n${spec.version}")

    /** Puts an imported model, unpacked in [dir] of boot storage, in place. */
    fun add(model: ImportedModel, dir: File) {
        model.save(dir)
        val spec = model.toSpec()
        complete(spec, dir)
        val to = storage.boot(path(model.id))
        to.parentFile?.mkdirs()
        if (!dir.renameTo(to)) throw IOException("Could not store the model.")
        Catalog.imported += spec
        set(model.id, BundleStatus.Installed)
    }

    /** Whether the installed [bundle] is the model in [dir]. Loading a model changes some bytes in it, but not its size. */
    fun isSame(bundle: String, dir: File): Boolean {
        fun sizes(d: File) = d.listFiles().orEmpty().filter { it.extension in listOf("onnx", "model", "npy") }.associate { it.name to it.length() }
        val mine = dir(bundle)
        return sizes(mine) == sizes(dir) && File(mine, "bundle.json").readBytes().contentEquals(File(dir, "bundle.json").readBytes()) &&
            tokenizer(mine).contentEquals(tokenizer(dir))
    }

    private fun tokenizer(dir: File) = File(dir, BundleConfig.load(File(dir, "bundle.json")).tokenizerFile).readBytes()

    fun cancel(bundle: String) {
        jobs.remove(bundle)?.cancel()
    }

    fun delete(bundle: String) {
        cancel(bundle)
        storage.delete(updatePath(bundle))
        storage.delete(path(bundle))
        _updates.update { it - bundle }
        if (Catalog.bundle(bundle)?.imported == true) {
            storage.delete("${VoiceStore.BUILTIN}/$bundle") // came with it, and cannot be downloaded
            Catalog.imported = Catalog.imported.filter { it.id != bundle }
            _status.update { it - bundle }
            voices().refresh()
        } else set(bundle, BundleStatus.NotInstalled)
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
        const val IMPORTING = "importing"
        private const val MARKER = ".complete"
        private const val SOURCE = ".source"

        private fun path(bundle: String) = "models/$bundle"
        private fun updatePath(bundle: String) = "updates/$bundle"
        private fun markerPath(bundle: String) = "${path(bundle)}/$MARKER"

        /** The marker holds the time and, since 0.2, the version on a second line. */
        fun installedVersion(storage: AppStorage, bundle: String): Int =
            storage.locate(markerPath(bundle)).takeIf { it.exists() }?.readLines()?.getOrNull(1)?.toIntOrNull() ?: 1
    }
}
