package dev.pockettts.core

import ai.onnxruntime.OnnxJavaType
import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OnnxValue
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import java.io.Closeable
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.nio.LongBuffer
import java.util.Random
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/** Generation knobs. Defaults follow the upstream Python package. */
data class SynthesisParams(
    /** Variance of the sampling noise; the 2026 models were tuned for 0.3. */
    val temperature: Float = 0.3f,
    /** Euler steps of the flow / LSD sampler head; null = the model's default (1 for released models). */
    val lsdSteps: Int? = null,
    /** End-of-speech logit threshold; null = the model's default (-4 for Kyutai's models). */
    val eosThreshold: Float? = null,
    /** Frames generated after the end-of-speech logit fires; null = model/heuristic default. */
    val framesAfterEos: Int? = null,
    val noiseClamp: Float? = null,
    val seed: Long? = null,
    val minFramesBeforeEos: Int = 6,
    /** Max tokens per text chunk; null = bundle default (50). */
    val maxTokensPerChunk: Int? = null,
    /** Frames decoded for the first audio packet (lower = faster start). */
    val firstChunkFrames: Int = 2,
    /**
     * Upper bound of frames per Mimi decoder call. Every call has a large fixed cost, so once
     * enough audio is buffered ahead of playback, frames are decoded in big batches.
     */
    val maxChunkFrames: Int = 16,
    /** Speed the caller will play the audio at (e.g. a screen reader's rate); sizes the buffer estimate. */
    val playbackRate: Float = 1f,
)

data class SynthesisStats(
    val chunks: Int,
    val frames: Int,
    val audioSeconds: Double,
    val firstAudioMs: Long,
    val totalMs: Long,
    val cancelled: Boolean,
    /** Time spent in the transformer, the sampler head and the audio decoder. */
    val lmMs: Long = 0,
    val flowMs: Long = 0,
    val decodeMs: Long = 0,
) {
    /** Real-time factor as "x faster than real time". */
    val speedFactor: Double get() = if (totalMs > 0) audioSeconds * 1000.0 / totalMs else 0.0
}

class EngineOptions(
    /** Precision of the transformer and sampler head (int8 is ~4x smaller and faster). */
    val precision: Precision = Precision.INT8,
    /**
     * Precision of the Mimi decoder. The int8 graph quantises activations per call, so its output
     * depends on how frames are batched; fp32 streams bit-identically whatever the chunking.
     */
    val decoderPrecision: Precision = Precision.FP32,
    val lmThreads: Int = 4,
    val decoderThreads: Int = 2,
    /** Longest voice prompt kept, in frames (12.5 frames per second). */
    val maxVoiceFrames: Int = 200,
    /**
     * Positions of the transformer KV cache. The export declares 1000, but a chunk needs at most
     * voice (<=201) + text (<=50) + audio (<=234) positions; a shorter cache makes every frame
     * cheaper with bit-identical output. 0 keeps the exported size.
     */
    val kvCacheLength: Int = 512,
    /**
     * ONNX Runtime worker threads busy-wait between ops by default. The transformer and the
     * decoder run concurrently, so spinning pools steal cores from each other.
     */
    val allowSpinning: Boolean = false,
    /** Run the decoder's convolutions with the XNNPACK execution provider (ARM-optimised). */
    val decoderXnnpack: Boolean = false,
    /** Writes numbers as words. Used only if the model cannot read digits. */
    val numbers: NumberText? = null,
) {
    enum class Precision { INT8, FP32 }
}

/**
 * Pocket TTS inference over the exported ONNX graphs of one language bundle:
 * `text_conditioner`, `flow_lm_main` (transformer), `flow_lm_flow` (sampler head),
 * `mimi_encoder` (voice cloning) and `mimi_decoder` (latents -> 24 kHz audio).
 *
 * Thread-safe: synthesis calls are serialised by an internal lock. Audio is streamed while the
 * transformer runs on a background thread, and every call can be cancelled between frames.
 */
class PocketTtsEngine(val bundleDir: File, val options: EngineOptions = EngineOptions()) : Closeable {
    val config: BundleConfig = BundleConfig.load(File(bundleDir, "bundle.json"))
    val tokenizer: SentencePieceTokenizer = SentencePieceTokenizer.load(File(bundleDir, config.tokenizerFile))
    val sampleRate: Int get() = config.sampleRate
    private val replacements = config.replaceCharacters ?: TextProcessor.replacementsFor(config.bundleName)

    private val env: OrtEnvironment = OrtEnvironment.getEnvironment()
    private val textConditioner: OrtSession
    private val lmMain: OrtSession
    private val lmFlow: OrtSession
    private val decoder: OrtSession
    private var encoder: OrtSession? = null
    private val encoderLock = Any()

    private val bos: FloatArray? = config.bosBeforeVoiceFile
        ?.let { File(bundleDir, it) }?.takeIf { it.exists() && config.insertBosBeforeVoice }
        ?.let { Npy.readFloats(it).second }

    private val lmInit: Array<OnnxTensor>
    private val mimiInit: Array<OnnxTensor>
    private val lock = ReentrantLock()
    private val producer = Executors.newSingleThreadExecutor { r -> Thread(r, "pocket-tts-lm").apply { isDaemon = true; priority = Thread.MAX_PRIORITY } }
    @Volatile private var closed = false
    private val nativeKv = config.kvCacheLength
    /** KV cache positions actually used (see [EngineOptions.kvCacheLength]); set when the graph is patched. */
    var kvCacheLength: Int = nativeKv
        private set
    /** Recurrent state layouts: from bundle.json, or inferred from the graphs when it has none. */
    private lateinit var lmState: List<StateEntry>
    private lateinit var mimiStateList: List<StateEntry>
    /**
     * Frames the decoder can look back on, if its memory wraps around (PocketTTS.cpp's exporter).
     * A batch overwrites the oldest ones before it reads them, so past this point batches must be small.
     */
    private val decoderMemoryFrames: Int
    private val lmNs = java.util.concurrent.atomic.AtomicLong()
    private val flowNs = java.util.concurrent.atomic.AtomicLong()
    /** Time spent creating the ONNX sessions. */
    val loadMs: Long

    init {
        val t0 = System.nanoTime()
        textConditioner = session(modelFile("text_conditioner", allowInt8 = false), 1)
        lmMain = session(patchedLm(modelFile("flow_lm_main", lmCandidates())), options.lmThreads)
        lmFlow = session(modelFile("flow_lm_flow"), 1)
        decoder = session(modelFile("mimi_decoder", allowInt8 = options.decoderPrecision == EngineOptions.Precision.INT8), options.decoderThreads, options.decoderXnnpack)
        kvCacheLength = if (!config.hasGrowingCache) declaredKvLength(lmMain) else if (options.kvCacheLength > 0) min(options.kvCacheLength, nativeKv) else nativeKv
        lmState = if (config.flowLmState.isNotEmpty()) config.flowLmState.map { e ->
            if (!config.hasGrowingCache && kvCacheLength != nativeKv && e.shape.any { it == nativeKv.toLong() })
                e.copy(shape = LongArray(e.shape.size) { i -> if (e.shape[i] == nativeKv.toLong()) kvCacheLength.toLong() else e.shape[i] })
            else e
        } else nameLmStates(inferStates(lmMain))
        mimiStateList = config.mimiState.ifEmpty { inferStates(decoder) }
        decoderMemoryFrames = if (config.mimiState.isNotEmpty()) Int.MAX_VALUE else
            mimiStateList.firstOrNull { it.shape.size == 4 }?.let { (it.shape[1] / DECODER_STEPS_PER_FRAME).toInt() } ?: Int.MAX_VALUE
        lmInit = lmState.map { createFilled(it) }.toTypedArray()
        mimiInit = mimiStateList.map { createFilled(it) }.toTypedArray()
        loadMs = (System.nanoTime() - t0) / 1_000_000
    }

    /** Number of transformer layers, or 6 (the usual) if the export does not say. */
    val layerCount: Int get() = lmState.mapNotNull { Regex("layers\\.(\\d+)").find(it.module)?.value }.distinct().size.takeIf { it > 0 } ?: 6

    val hasVoiceCloning: Boolean get() = File(bundleDir, "mimi_encoder.onnx").exists() || File(bundleDir, "mimi_encoder_int8.onnx").exists()

    /**
     * Re-declares the transformer's KV cache length in place (see [OnnxShapePatcher]); the
     * actual length is then read back from the loaded graph, so a file patched by an earlier
     * run (or left half-patched) is handled too.
     */
    private fun patchedLm(file: File): File {
        val target = options.kvCacheLength
        // Older versions kept a patched copy next to the original; drop it.
        File(bundleDir, ".patched").deleteRecursively()
        bundleDir.listFiles()?.filter { Regex(""".*\.kv\d+\.(onnx|ok|tmp)""").matches(it.name) }?.forEach { it.delete() }
        if (!config.hasGrowingCache && target in 128 until nativeKv && nativeKv in 128..16383) {
            runCatching { OnnxShapePatcher.patchFile(file, nativeKv, target) }
                .onFailure { System.err.println("KV cache patch skipped: $it") }
        }
        return file
    }

    /** KV cache length the loaded transformer graph declares (largest dim of its first cache state). */
    private fun declaredKvLength(s: OrtSession): Int {
        val cache = s.inputInfo.values.map { it.info }.filterIsInstance<ai.onnxruntime.TensorInfo>()
            .firstOrNull { it.shape.size >= 4 && (it.type == OnnxJavaType.FLOAT || it.type == OnnxJavaType.FLOAT16) }
        return cache?.shape?.max()?.toInt()?.takeIf { it > 0 } ?: nativeKv
    }

    private fun lmCandidates(): List<String> = when (options.precision) {
        EngineOptions.Precision.INT8 -> listOf("_int8", "_int4", "")
        EngineOptions.Precision.FP32 -> listOf("", "_int8", "_int4")
    }

    /** Graph-declared state inputs, zero-filled: the convention of exporters without a manifest (PocketTTS.cpp). */
    private fun inferStates(s: OrtSession): List<StateEntry> {
        val outs = s.outputNames
        return s.inputInfo.entries.filter { it.key.startsWith("state_") }
            .sortedBy { it.key.removePrefix("state_").toIntOrNull() ?: Int.MAX_VALUE }
            .mapIndexed { i, (name, info) ->
                val ti = info.info as ai.onnxruntime.TensorInfo
                val dtype = when (ti.type) {
                    OnnxJavaType.FLOAT -> "float32"
                    OnnxJavaType.FLOAT16 -> "float16"
                    OnnxJavaType.INT64 -> "int64"
                    OnnxJavaType.BOOL -> "bool"
                    else -> error("Unsupported state type ${ti.type} for $name")
                }
                val outName = "out_$name"
                require(outName in outs) { "Graph has state input $name but no output $outName" }
                StateEntry(i, name, outName, "", "", dtype, "zeros", LongArray(ti.shape.size) { d -> maxOf(0L, ti.shape[d]) })
            }
    }

    /**
     * Names the transformer states of PocketTTS.cpp's exporter, so saved voices can be mapped onto
     * them: per layer the keys and the values `[1, positions, heads, dim]`, then the position.
     */
    private fun nameLmStates(states: List<StateEntry>): List<StateEntry> {
        val split = states.isNotEmpty() && states.size % 3 == 0 && states.chunked(3).all { (k, v, step) ->
            k.shape.size == 4 && v.shape.contentEquals(k.shape) && step.dtype == "int64" && step.elementCount == 1L
        }
        if (!split) return states
        return states.mapIndexed { i, e ->
            e.copy(module = "transformer.layers.${i / 3}.self_attn", key = listOf(CACHE_KEYS, CACHE_VALUES, "step")[i % 3])
        }
    }

    private fun modelFile(stem: String, allowInt8: Boolean = options.precision == EngineOptions.Precision.INT8): File =
        modelFile(stem, if (allowInt8) listOf("_int8", "", "_int4") else listOf("", "_int8", "_int4"))

    private fun modelFile(stem: String, suffixes: List<String>): File {
        for (s in suffixes) File(bundleDir, "$stem$s.onnx").takeIf { it.exists() }?.let { return it }
        error("Missing $stem model in $bundleDir")
    }

    private fun session(file: File, threads: Int, xnnpack: Boolean = false): OrtSession {
        val opts = OrtSession.SessionOptions()
        if (xnnpack) {
            // XNNPACK has its own pool; keep ORT's pool minimal so they don't compete.
            opts.addXnnpack(mapOf("intra_op_num_threads" to max(1, threads).toString()))
            opts.setIntraOpNumThreads(1)
        } else {
            opts.setIntraOpNumThreads(max(1, threads))
        }
        if (!options.allowSpinning) opts.addConfigEntry("session.intra_op.allow_spinning", "0")
        opts.setInterOpNumThreads(1)
        opts.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
        opts.setExecutionMode(OrtSession.SessionOptions.ExecutionMode.SEQUENTIAL)
        return env.createSession(file.absolutePath, opts)
    }

    // ---------------------------------------------------------------- tensors

    private fun createFilled(e: StateEntry): OnnxTensor {
        val n = e.elementCount.toInt()
        return when (e.dtype) {
            "float32" -> {
                val bb = ByteBuffer.allocateDirect(n * 4).order(ByteOrder.nativeOrder())
                val fb = bb.asFloatBuffer()
                val v = when (e.fill) { "nan" -> Float.NaN; "ones" -> 1f; else -> 0f }
                if (v != 0f) for (i in 0 until n) fb.put(i, v)
                OnnxTensor.createTensor(env, fb, e.shape)
            }
            "int64" -> {
                val bb = ByteBuffer.allocateDirect(n * 8).order(ByteOrder.nativeOrder())
                val lb = bb.asLongBuffer()
                if (e.fill == "ones") for (i in 0 until n) lb.put(i, 1L)
                OnnxTensor.createTensor(env, lb, e.shape)
            }
            "bool" -> {
                val bb = ByteBuffer.allocateDirect(max(n, 0)).order(ByteOrder.nativeOrder())
                if (e.fill == "ones") for (i in 0 until n) bb.put(i, 1)
                OnnxTensor.createTensor(env, bb, e.shape, OnnxJavaType.BOOL)
            }
            "float16" -> {
                val bb = ByteBuffer.allocateDirect(n * 2).order(ByteOrder.nativeOrder())
                val bits: Short = when (e.fill) { "nan" -> 0x7E00; "ones" -> 0x3C00; else -> 0 }.toShort()
                if (bits.toInt() != 0) for (i in 0 until n) bb.putShort(i * 2, bits)
                OnnxTensor.createTensor(env, bb, e.shape, OnnxJavaType.FLOAT16)
            }
            else -> error("Unsupported state dtype ${e.dtype}")
        }
    }

    private fun floatTensor(data: FloatArray, vararg shape: Long): OnnxTensor =
        OnnxTensor.createTensor(env, FloatBuffer.wrap(data), shape)

    private fun emptyFloat(vararg shape: Long): OnnxTensor = OnnxTensor.createTensor(env, FloatBuffer.allocate(0), shape)

    private fun OnnxValue.floats(): FloatArray {
        val fb = (this as OnnxTensor).floatBuffer
        return FloatArray(fb.remaining()).also { fb.get(it) }
    }

    private fun closeAll(ts: Array<OnnxTensor>?) { ts?.forEach { runCatching { it.close() } } }

    // ---------------------------------------------------------------- transformer

    private class LmOut(val conditioning: OnnxTensor, val eos: Float, val state: Array<OnnxTensor>)

    private fun runLm(sequence: OnnxTensor, textEmb: OnnxTensor, state: Array<OnnxTensor>): LmOut {
        val inputs = HashMap<String, OnnxTensor>(lmState.size + 2)
        inputs["sequence"] = sequence
        inputs["text_embeddings"] = textEmb
        lmState.forEachIndexed { i, e -> inputs[e.inputName] = state[i] }
        val t0 = System.nanoTime()
        val r = lmMain.run(inputs)
        lmNs.addAndGet(System.nanoTime() - t0)
        val newState = Array(lmState.size) { i -> r.get(lmState[i].outputName).get() as OnnxTensor }
        val eosT = r.get("eos_logit").get() as OnnxTensor
        val eos = eosT.floatBuffer.get(0)
        eosT.close()
        return LmOut(r.get("conditioning").get() as OnnxTensor, eos, newState)
    }

    /** A voice prompt already run through the transformer: the KV cache to start every chunk from. */
    inner class ConditionedVoice internal constructor(internal val state: Array<OnnxTensor>, val promptFrames: Int) : Closeable {
        @Volatile private var released = false
        val engine: PocketTtsEngine get() = this@PocketTtsEngine
        override fun close() {
            if (!released) { released = true; closeAll(state) }
        }
        internal fun check() = check(!released) { "Voice was released" }
    }

    /** Runs the voice prompt through the transformer once; reuse the result for many utterances. */
    fun conditionVoice(prompt: VoicePrompt): ConditionedVoice = lock.withLock {
        check(!closed)
        when (prompt) {
            is VoicePrompt.Embedding -> {
                val emb = prompt.truncated(options.maxVoiceFrames)
                require(emb.dim == config.conditioningDim) { "Voice embedding has dim ${emb.dim}, model expects ${config.conditioningDim}" }
                val data = if (bos != null) bos + emb.data else emb.data
                val frames = emb.frames + (if (bos != null) bos.size / emb.dim else 0)
                val e = floatTensor(data, 1, frames.toLong(), emb.dim.toLong())
                val seq = emptyFloat(1, 0, config.latentDim.toLong())
                try {
                    val out = runLm(seq, e, lmInit)
                    out.conditioning.close()
                    ConditionedVoice(out.state, frames)
                } finally {
                    e.close(); seq.close()
                }
            }
            is VoicePrompt.State -> ConditionedVoice(importState(prompt.tensors), promptFramesOf(prompt.tensors))
        }
    }

    private fun promptFramesOf(t: Map<String, RawTensor>): Int =
        t.entries.firstOrNull { it.key.endsWith("/offset") }?.value?.longs()?.firstOrNull()?.toInt()
            ?: t.entries.firstOrNull { it.key.endsWith("/cache") }?.value?.shape?.getOrNull(2)?.toInt() ?: 0

    /** Maps a saved model state onto the graph's state inputs (as `_state_from_model_state` does). */
    private fun importState(tensors: Map<String, RawTensor>): Array<OnnxTensor> {
        val grouped = HashMap<String, MutableMap<String, RawTensor>>()
        for ((k, v) in tensors) {
            val slash = k.indexOf('/')
            if (slash < 0) continue
            grouped.getOrPut(k.substring(0, slash)) { HashMap() }[k.substring(slash + 1)] = v
        }
        return Array(lmState.size) { i ->
            val e = lmState[i]
            val module = grouped[e.module] ?: emptyMap()
            var src = module[e.key]
            if (src == null && e.key == "step") {
                val step = when {
                    module["offset"] != null && module["end_offset"] == null -> module["offset"]!!.longs()[0]
                    module["current_end"] != null -> module["current_end"]!!.shape[0]
                    else -> 0L
                }
                src = RawTensor("I64", longArrayOf(1), ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putLong(0, step))
            }
            if (e.key == CACHE_KEYS || e.key == CACHE_VALUES) src = module["cache"]?.half(if (e.key == CACHE_KEYS) 0 else 1)
            // Without this the voice would be ignored, and the model would speak in a random one.
            require(src != null || e.key !in listOf("cache", CACHE_KEYS, CACHE_VALUES)) { "This voice was made for another model" }
            when {
                src == null -> createFilled(e)
                // A growing cache is exactly as long as what it holds.
                e.key == "cache" && config.hasGrowingCache ->
                    adapt(src, e.copy(shape = e.shape.copyOf().also { it[2] = min(src.shape[2], promptFramesOf(tensors).toLong()) }))
                else -> adapt(src, e)
            }
        }
    }

    /** Half [i] of a saved `[2, ...]` cache, which holds the keys and the values in one tensor. */
    private fun RawTensor.half(i: Int): RawTensor {
        require(shape.size == 5 && shape[0] == 2L) { "This voice was made for another model" }
        val all = floats()
        return RawTensor.ofFloats(shape.copyOfRange(1, 5), all.copyOfRange(i * all.size / 2, (i + 1) * all.size / 2))
    }

    private fun adapt(src: RawTensor, e: StateEntry): OnnxTensor {
        val n = e.elementCount.toInt()
        when (e.dtype) {
            "float32" -> {
                val s = if (src.dtype == "F32") src.floats() else src.longs().map { it.toFloat() }.toFloatArray()
                val target = if (s.size == n) s else {
                    val t = FloatArray(n) { when (e.fill) { "nan" -> Float.NaN; "ones" -> 1f; else -> 0f } }
                    if (src.shape.size == e.shape.size) sliceCopy(s, src.shape, t, e.shape)
                    t
                }
                val bb = ByteBuffer.allocateDirect(n * 4).order(ByteOrder.nativeOrder())
                bb.asFloatBuffer().put(target)
                return OnnxTensor.createTensor(env, bb.asFloatBuffer(), e.shape)
            }
            "int64" -> {
                val s = if (src.dtype == "F32") src.floats().map { it.toLong() }.toLongArray() else src.longs()
                val t = LongArray(n) { if (e.fill == "ones") 1L else 0L }
                if (s.size == n) s.copyInto(t) else for (i in 0 until min(n, s.size)) t[i] = s[i]
                return OnnxTensor.createTensor(env, LongBuffer.wrap(t), e.shape)
            }
            "float16" -> {
                val t = FloatArray(n)
                sliceCopy(src.floats(), src.shape, t, e.shape)
                val bb = ByteBuffer.allocateDirect(n * 2).order(ByteOrder.nativeOrder())
                for (i in 0 until n) if (t[i] != 0f) bb.putShort(i * 2, floatToHalf(t[i]))
                return OnnxTensor.createTensor(env, bb, e.shape, OnnxJavaType.FLOAT16)
            }
            else -> return createFilled(e)
        }
    }

    /** Copies the overlapping hyper-rectangle of two row-major arrays of equal rank. */
    private fun sliceCopy(src: FloatArray, sShape: LongArray, dst: FloatArray, dShape: LongArray) {
        val rank = sShape.size
        val overlap = IntArray(rank) { min(sShape[it], dShape[it]).toInt() }
        if (overlap.any { it == 0 }) return
        val sStride = IntArray(rank); val dStride = IntArray(rank)
        sStride[rank - 1] = 1; dStride[rank - 1] = 1
        for (d in rank - 2 downTo 0) { sStride[d] = sStride[d + 1] * sShape[d + 1].toInt(); dStride[d] = dStride[d + 1] * dShape[d + 1].toInt() }
        val idx = IntArray(rank - 1)
        while (true) {
            var so = 0; var doff = 0
            for (d in 0 until rank - 1) { so += idx[d] * sStride[d]; doff += idx[d] * dStride[d] }
            System.arraycopy(src, so, dst, doff, overlap[rank - 1])
            var d = rank - 2
            while (d >= 0) { idx[d]++; if (idx[d] < overlap[d]) break; idx[d] = 0; d-- }
            if (d < 0) break
        }
    }

    // ---------------------------------------------------------------- voice cloning

    /**
     * Encodes a reference recording (mono, any sample rate) into a speaker embedding. 5-15 s of
     * clean speech works best; the audio's quality and room sound are reproduced too.
     */
    fun encodeVoice(audio: Audio, maxSeconds: Double = options.maxVoiceFrames / config.frameRate): VoicePrompt.Embedding {
        var pcm = if (audio.sampleRate != sampleRate) AudioOps.resample(audio.samples, audio.sampleRate, sampleRate) else audio.samples
        val maxLen = (maxSeconds * sampleRate).toInt()
        if (pcm.size > maxLen) pcm = pcm.copyOf(maxLen)
        require(pcm.size >= config.samplesPerFrame) { "Reference audio is too short" }
        val enc = synchronized(encoderLock) {
            encoder ?: session(modelFile("mimi_encoder", allowInt8 = false), options.lmThreads).also { encoder = it }
        }
        floatTensor(pcm, 1, 1, pcm.size.toLong()).use { x ->
            enc.run(mapOf("audio" to x)).use { r ->
                val t = r.get(0) as OnnxTensor
                val shape = t.info.shape
                val dim = shape.last().toInt()
                val data = t.floats()
                return VoicePrompt.Embedding(data.size / dim, dim, data)
            }
        }
    }

    /** Frees the (large, rarely used) voice encoder until it is needed again. */
    fun releaseEncoder() = synchronized(encoderLock) { encoder?.close(); encoder = null }

    // ---------------------------------------------------------------- synthesis

    /** Signals cancellation to a running [synthesize] call. Cancelling [parent] cancels this one too, but not the reverse. */
    class CancelToken(private val parent: CancelToken? = null) {
        private val flag = AtomicBoolean(false)
        fun cancel() = flag.set(true)
        val isCancelled: Boolean get() = flag.get() || parent?.isCancelled == true
    }

    private sealed class Item {
        class Latent(val v: FloatArray) : Item()
        object ChunkEnd : Item()
        object Done : Item()
        class Failed(val e: Throwable) : Item()
    }

    /** Whether digits were in the training data. Most models apart from the English ones learned numbers as words. */
    val readsDigits: Boolean by lazy { ('0'..'9').all { tokenizer.knows(it) } }
    private val knownSigns by lazy { "%&@+€$₹".filter { tokenizer.knows(it) } }

    /** Text chunks as they will be generated (after normalisation and splitting). */
    fun planChunks(text: String, params: SynthesisParams = SynthesisParams()): List<TextProcessor.Prepared> {
        val maxTokens = params.maxTokensPerChunk ?: config.maxTokenPerChunk
        var t = text
        if (!readsDigits) options.numbers?.let { n -> t = n.apply(t) { it in knownSigns } }
        for ((from, to) in replacements) t = t.replace(from, to)
        return TextProcessor.splitIntoChunks(t, maxTokens) { tokenizer.encode(it).size }
            .mapNotNull { prepare(it) }
    }

    private fun prepare(chunk: String) = TextProcessor.prepare(
        chunk,
        padWithSpacesForShortInputs = config.padWithSpacesForShortInputs,
        removeSemicolons = config.removeSemicolons,
        appendTerminalPunctuation = config.appendTerminalPunctuation,
        replaceCharacters = replacements,
    )

    /**
     * Synthesises [text] with [voice], streaming 24 kHz float PCM to [onAudio] on the calling
     * thread as soon as it is decoded. Returns when done or after [cancel] fires.
     */
    fun synthesize(
        text: String,
        voice: ConditionedVoice,
        params: SynthesisParams = SynthesisParams(),
        cancel: CancelToken = CancelToken(),
        onLatent: ((FloatArray) -> Unit)? = null,
        onAudio: (FloatArray) -> Unit,
    ): SynthesisStats = lock.withLock {
        check(!closed) { "Engine closed" }
        voice.check()
        require(voice.engine === this) { "Voice belongs to another engine" }
        val start = System.nanoTime()
        val chunks = planChunks(text, params)
        if (chunks.isEmpty()) return SynthesisStats(0, 0, 0.0, 0, 0, false)
        lmNs.set(0); flowNs.set(0)
        var decodeNs = 0L

        val queue = LinkedBlockingQueue<Item>()
        val producerDone = java.util.concurrent.CountDownLatch(1)
        producer.execute {
            try {
                for (chunk in chunks) {
                    if (cancel.isCancelled) break
                    generateLatents(chunk, voice, params, cancel) { queue.put(Item.Latent(it)) }
                    queue.put(Item.ChunkEnd)
                }
                queue.put(Item.Done)
            } catch (t: Throwable) {
                queue.put(Item.Failed(t))
            } finally {
                producerDone.countDown()
            }
        }

        var mimiState: Array<OnnxTensor>? = null // null = initial state
        var firstAudioNs = 0L
        var frames = 0
        var samples = 0L
        var decodedPackets = 0
        var framesInChunk = 0 // since the decoder's memory was last cleared
        val pending = ArrayList<FloatArray>()
        var failure: Throwable? = null

        fun decode(n: Int) {
            if (n <= 0) return
            val take = pending.subList(0, n)
            val flat = FloatArray(n * config.latentDim)
            take.forEachIndexed { i, v -> v.copyInto(flat, i * config.latentDim) }
            take.clear()
            val inputs = HashMap<String, OnnxTensor>(mimiStateList.size + 1)
            val lat = floatTensor(flat, 1, n.toLong(), config.latentDim.toLong())
            inputs["latent"] = lat
            val cur = mimiState ?: mimiInit
            mimiStateList.forEachIndexed { i, e -> inputs[e.inputName] = cur[i] }
            val td = System.nanoTime()
            val r = decoder.run(inputs)
            decodeNs += System.nanoTime() - td
            lat.close()
            val audioT = (r.get("audio_frame").orElse(null) ?: r.get(0)) as OnnxTensor
            val pcm = audioT.floats()
            audioT.close()
            val next = Array(mimiStateList.size) { i -> r.get(mimiStateList[i].outputName).get() as OnnxTensor }
            closeAll(mimiState)
            mimiState = next
            frames += n
            framesInChunk += n
            samples += pcm.size
            decodedPackets++
            if (firstAudioNs == 0L) firstAudioNs = System.nanoTime()
            if (!cancel.isCancelled) onAudio(pcm)
        }

        val maxBatch = max(1, params.maxChunkFrames)
        fun batchLimit() = min(maxBatch, max(SMALL_BATCH, decoderMemoryFrames - framesInChunk))
        val rate = params.playbackRate.coerceIn(0.1f, 10f)

        /** Seconds of decoded audio not yet played, assuming playback started at the first packet. */
        fun bufferedSec(): Double =
            samples.toDouble() / sampleRate / rate - (System.nanoTime() - firstAudioNs) / 1e9

        /** Frames to wait for before the next decoder call: small when playback is about to starve. */
        fun targetSize(): Int {
            if (decodedPackets == 0) return params.firstChunkFrames.coerceIn(1, maxBatch)
            val b = bufferedSec()
            return when {
                b < 0.4 -> 1
                b < 1.2 -> min(4, maxBatch)
                else -> batchLimit()
            }
        }

        fun maybeDecode() {
            while (pending.isNotEmpty() && !cancel.isCancelled && pending.size >= targetSize()) {
                decode(min(pending.size, batchLimit()))
            }
        }

        try {
            loop@ while (true) {
                val item = queue.poll(30, TimeUnit.MILLISECONDS)
                if (cancel.isCancelled) break
                if (item == null) { maybeDecode(); continue } // playback may be catching up
                val batch = ArrayList<Item>()
                batch.add(item)
                queue.drainTo(batch)
                for (entry in batch) {
                    when (entry) {
                        is Item.Latent -> {
                            onLatent?.invoke(entry.v)
                            pending.add(entry.v)
                        }
                        Item.ChunkEnd -> {
                            while (pending.isNotEmpty() && !cancel.isCancelled) decode(min(pending.size, batchLimit()))
                            closeAll(mimiState); mimiState = null; framesInChunk = 0
                        }
                        Item.Done -> break@loop
                        is Item.Failed -> { failure = entry.e; break@loop }
                    }
                }
                maybeDecode()
            }
        } finally {
            if (failure != null || cancel.isCancelled) cancel.cancel()
            producerDone.await()
            queue.clear()
            closeAll(mimiState)
        }
        failure?.let { throw it }
        val now = System.nanoTime()
        SynthesisStats(
            chunks = chunks.size,
            frames = frames,
            audioSeconds = samples.toDouble() / sampleRate,
            firstAudioMs = if (firstAudioNs == 0L) -1 else (firstAudioNs - start) / 1_000_000,
            totalMs = (now - start) / 1_000_000,
            cancelled = cancel.isCancelled,
            lmMs = lmNs.get() / 1_000_000,
            flowMs = flowNs.get() / 1_000_000,
            decodeMs = decodeNs / 1_000_000,
        )
    }

    /** Convenience: synthesise everything into one buffer. */
    fun synthesizeToAudio(text: String, voice: ConditionedVoice, params: SynthesisParams = SynthesisParams(), cancel: CancelToken = CancelToken()): Pair<Audio, SynthesisStats> {
        val parts = ArrayList<FloatArray>()
        val stats = synthesize(text, voice, params, cancel, onAudio = { parts.add(it) })
        return Audio(AudioOps.concat(parts), sampleRate) to stats
    }

    /** The autoregressive loop for one chunk (runs on the producer thread). */
    private fun generateLatents(
        chunk: TextProcessor.Prepared,
        voice: ConditionedVoice,
        params: SynthesisParams,
        cancel: CancelToken,
        emit: (FloatArray) -> Unit,
    ) {
        val ids = tokenizer.encode(chunk.text)
        if (ids.isEmpty()) return
        val framesAfterEos = params.framesAfterEos ?: config.recommendedFramesAfterEos ?: (chunk.framesAfterEosGuess + 2)
        val room = kvCacheLength - voice.promptFrames - ids.size - 2
        val maxFrames = min(ceil((ids.size / 3.0 + 2.0) * config.frameRate).toInt(), room)
        val rng = params.seed?.let { Random(it) } ?: Random()
        val std = sqrt(max(0f, params.temperature).toDouble())
        val lsd = max(1, params.lsdSteps ?: config.lsdSteps ?: 1)
        val eosThreshold = params.eosThreshold ?: config.eosThreshold ?: -4f
        val dt = 1f / lsd
        val latentDim = config.latentDim

        val tokenT = OnnxTensor.createTensor(env, LongBuffer.wrap(LongArray(ids.size) { ids[it].toLong() }), longArrayOf(1, ids.size.toLong()))
        val textEmb = textConditioner.run(mapOf("token_ids" to tokenT)).let { r -> (r.get(0) as OnnxTensor) }
        tokenT.close()
        val emptySeq = emptyFloat(1, 0, latentDim.toLong())
        val emptyText = emptyFloat(1, 0, config.conditioningDim.toLong())
        val sArr = Array(lsd) { floatTensor(floatArrayOf(it * dt), 1, 1) }
        val tArr = Array(lsd) { floatTensor(floatArrayOf(it * dt + dt), 1, 1) }
        var state: Array<OnnxTensor>? = null
        try {
            val first = runLm(emptySeq, textEmb, voice.state)
            first.conditioning.close()
            state = first.state
            var cur = FloatArray(latentDim) { Float.NaN }
            var eosStep = -1
            for (step in 0 until maxFrames) {
                if (cancel.isCancelled) return
                val seq = floatTensor(cur, 1, 1, latentDim.toLong())
                val out = runLm(seq, emptyText, state!!)
                seq.close()
                closeAll(state)
                state = out.state
                try {
                    if (eosStep < 0 && out.eos > eosThreshold && step >= params.minFramesBeforeEos) eosStep = step
                    if (eosStep >= 0 && step >= eosStep + framesAfterEos) return
                    val x = FloatArray(latentDim)
                    if (std > 0) for (i in 0 until latentDim) {
                        var v = (rng.nextGaussian() * std).toFloat()
                        params.noiseClamp?.let { c -> v = v.coerceIn(-c, c) }
                        x[i] = v
                    }
                    if (config.sampler == BundleConfig.Sampler.DIRECT) {
                        val noise = floatTensor(x, 1, latentDim.toLong())
                        val tf = System.nanoTime()
                        lmFlow.run(mapOf("c" to out.conditioning, "x" to noise)).use { r -> (r.get(0) as OnnxTensor).floatBuffer.get(x) }
                        flowNs.addAndGet(System.nanoTime() - tf)
                        noise.close()
                    } else for (k in 0 until lsd) {
                        val xt = floatTensor(x, 1, latentDim.toLong())
                        val tf = System.nanoTime()
                        lmFlow.run(mapOf("c" to out.conditioning, "s" to sArr[k], "t" to tArr[k], "x" to xt)).use { r ->
                            flowNs.addAndGet(System.nanoTime() - tf)
                            val v = (r.get(0) as OnnxTensor).floatBuffer
                            for (i in 0 until latentDim) x[i] += v.get(i) * dt
                        }
                        xt.close()
                    }
                    emit(x.copyOf())
                    cur = x
                } finally {
                    out.conditioning.close()
                }
            }
        } finally {
            closeAll(state)
            textEmb.close(); emptySeq.close(); emptyText.close()
            sArr.forEach { it.close() }; tArr.forEach { it.close() }
        }
    }

    /** Saved position 0 of every layer's keys and values, to compare voices in tests. */
    internal fun firstPosition(voice: ConditionedVoice): List<FloatArray> =
        lmState.indices.filter { "cache" in lmState[it].key }.flatMap { i ->
            val b = voice.state[i].floatBuffer // widened from half precision
            val s = voice.state[i].info.shape
            val size = (s[s.size - 2] * s[s.size - 1]).toInt()
            val starts = if (s.size == 4) listOf(0) else listOf(0, b.capacity() / 2) // keys and values in one
            starts.map { at -> FloatArray(size) { b.get(at + it) } }
        }

    private companion object {
        const val CACHE_KEYS = "cache_k"
        const val CACHE_VALUES = "cache_v"
        /** Mimi's decoder transformer runs at 200 steps per second, for 12.5 frames. */
        const val DECODER_STEPS_PER_FRAME = 16
        /** Costs little speed, and stays within a few percent of decoding frame by frame. */
        const val SMALL_BATCH = 4
    }

    override fun close() {
        if (closed) return
        lock.withLock {
            closed = true
            producer.shutdownNow()
            listOf(textConditioner, lmMain, lmFlow, decoder).forEach { runCatching { it.close() } }
            releaseEncoder()
            closeAll(lmInit); closeAll(mimiInit)
        }
    }
}
