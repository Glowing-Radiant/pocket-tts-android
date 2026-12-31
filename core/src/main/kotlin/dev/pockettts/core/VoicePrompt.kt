package dev.pockettts.core

import java.io.File
import java.nio.ByteBuffer
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/** What a voice is conditioned on. */
sealed class VoicePrompt {
    /**
     * Speaker embedding sequence `[frames, dim]` produced by the Mimi encoder (+ speaker
     * projection) from a reference recording. Small, editable, and model-specific.
     */
    class Embedding(val frames: Int, val dim: Int, val data: FloatArray) : VoicePrompt() {
        init { require(data.size == frames * dim) { "Embedding size mismatch: ${data.size} != $frames x $dim" } }

        fun save(file: File, metadata: Map<String, String> = emptyMap()) {
            Safetensors.write(file, mapOf(KEY to RawTensor.ofFloats(longArrayOf(1, frames.toLong(), dim.toLong()), data)), metadata)
        }

        /** Keeps at most [maxFrames] frames (the prompt shares the KV cache with the text and audio). */
        fun truncated(maxFrames: Int): Embedding =
            if (frames <= maxFrames) this else Embedding(maxFrames, dim, data.copyOf(maxFrames * dim))

        /** The frames without their mean, each scaled to length 1. */
        private fun soundsOnly(): FloatArray {
            val mean = FloatArray(dim)
            for (i in data.indices) mean[i % dim] += data[i] / frames
            val out = FloatArray(data.size) { data[it] - mean[it % dim] }
            for (f in 0 until frames) {
                var n = 0f
                for (d in f * dim until (f + 1) * dim) n += out[d] * out[d]
                val scale = 1 / max(sqrt(n), 1e-6f)
                for (d in f * dim until (f + 1) * dim) out[d] *= scale
            }
            return out
        }

        companion object {
            const val KEY = "speaker_embedding"

            fun load(file: File): Embedding {
                val t = Safetensors.read(file)[KEY] ?: error("$file has no '$KEY' tensor")
                val dim = t.shape.last().toInt()
                val frames = (t.elementCount / dim).toInt()
                return Embedding(frames, dim, t.floats())
            }

            /**
             * Frame-wise interpolation of two embeddings of the same text (experimental "voice blending").
             * The voices never speak in step, so their frames are paired by sound first ([align]): mixing
             * different sounds gives a voice that resembles neither. The voice with more weight sets the timing.
             */
            fun blend(a: Embedding, b: Embedding, weightOfB: Float): Embedding {
                require(a.dim == b.dim) { "Embedding dims differ" }
                val w = weightOfB.coerceIn(0f, 1f)
                if (w > 0.5f) return blend(b, a, 1 - w)
                val dim = a.dim
                val partner = FloatArray(a.data.size) // for each frame of a, the mean of its frames in b
                val count = IntArray(a.frames)
                for ((i, j) in align(a, b)) {
                    count[i]++
                    for (d in 0 until dim) partner[i * dim + d] += b.data[j * dim + d]
                }
                return Embedding(a.frames, dim, FloatArray(a.data.size) { a.data[it] * (1 - w) + partner[it] / count[it / dim] * w })
            }

            /**
             * Dynamic time warping: pairs of frames that sound alike, in order, covering every frame of both.
             * What sets a voice apart from the other throughout is removed before frames are compared.
             */
            internal fun align(a: Embedding, b: Embedding): List<Pair<Int, Int>> {
                require(a.frames > 0 && b.frames > 0) { "Empty embedding" }
                val x = a.soundsOnly()
                val y = b.soundsOnly()
                val cost = Array(a.frames + 1) { DoubleArray(b.frames + 1) { Double.POSITIVE_INFINITY } }
                cost[0][0] = 0.0
                for (i in 1..a.frames) for (j in 1..b.frames) {
                    var similarity = 0f
                    for (d in 0 until a.dim) similarity += x[(i - 1) * a.dim + d] * y[(j - 1) * a.dim + d]
                    cost[i][j] = 1 - similarity + min(cost[i - 1][j - 1], min(cost[i - 1][j], cost[i][j - 1]) + HOLD_COST)
                }
                val path = ArrayList<Pair<Int, Int>>()
                var i = a.frames
                var j = b.frames
                while (i > 0 && j > 0) {
                    path.add(i - 1 to j - 1)
                    val step = cost[i - 1][j - 1]
                    val held = min(cost[i - 1][j], cost[i][j - 1]) + HOLD_COST
                    when {
                        step <= held -> { i--; j-- }
                        cost[i - 1][j] <= cost[i][j - 1] -> i--
                        else -> j--
                    }
                }
                return path.asReversed()
            }

            /** Discourages holding one voice still while the other moves on. */
            private const val HOLD_COST = 0.1
        }
    }

    companion object {
        /** Reads a voice file of any kind: a speaker embedding, or a transformer state. */
        fun load(file: File): VoicePrompt {
            if (file.extension.equals("bin", ignoreCase = true)) return readBin(file)
            val t = Safetensors.read(file)
            return if (Embedding.KEY in t) Embedding.load(file) else State(t)
        }

        /** The embedding format of some ONNX exports, all big-endian: int32 dim, int32 number of values, float32 values. */
        private fun readBin(file: File): Embedding {
            val b = ByteBuffer.wrap(file.readBytes()) // big-endian unless told otherwise
            require(b.remaining() >= 8) { "$file is not a voice" }
            val dim = b.getInt()
            val n = b.getInt()
            require(dim in 1..8192 && n > 0 && n % dim == 0 && b.remaining().toLong() == n * 4L) { "$file is not a voice" }
            return Embedding(n / dim, dim, FloatArray(n).also { b.asFloatBuffer().get(it) })
        }
    }

    /**
     * A precomputed transformer state ("model state" safetensors, as exported by
     * `pocket-tts export-voice` and shipped for the predefined voices). Keys look like
     * `transformer.layers.0.self_attn/cache`.
     */
    class State(val tensors: Map<String, RawTensor>) : VoicePrompt() {
        companion object {
            fun load(file: File) = State(Safetensors.read(file))
        }
    }
}
