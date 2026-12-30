package dev.pockettts.core

import java.io.File
import java.nio.ByteBuffer
import kotlin.math.max
import kotlin.math.min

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

        /** Linear time-stretch of the frame sequence to [newFrames] frames. */
        fun resampledTo(newFrames: Int): Embedding {
            if (newFrames == frames) return this
            val out = FloatArray(newFrames * dim)
            for (i in 0 until newFrames) {
                val src = if (newFrames == 1) 0.0 else i.toDouble() * (frames - 1) / (newFrames - 1)
                val a = src.toInt().coerceIn(0, frames - 1)
                val b = min(a + 1, frames - 1)
                val w = (src - a).toFloat()
                for (d in 0 until dim) out[i * dim + d] = data[a * dim + d] * (1 - w) + data[b * dim + d] * w
            }
            return Embedding(newFrames, dim, out)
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
             * Frame-wise interpolation of two embeddings (experimental "voice blending"). Both are
             * stretched to a common length first; works best when both prompts say the same text.
             */
            fun blend(a: Embedding, b: Embedding, weightOfB: Float): Embedding {
                require(a.dim == b.dim) { "Embedding dims differ" }
                val n = max(a.frames, b.frames)
                val ra = a.resampledTo(n)
                val rb = b.resampledTo(n)
                val w = weightOfB.coerceIn(0f, 1f)
                return Embedding(n, a.dim, FloatArray(n * a.dim) { ra.data[it] * (1 - w) + rb.data[it] * w })
            }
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
