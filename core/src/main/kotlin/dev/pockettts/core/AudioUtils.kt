package dev.pockettts.core

import java.io.File
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/** Mono float audio in [-1, 1]. */
class Audio(val samples: FloatArray, val sampleRate: Int) {
    val durationSec: Double get() = samples.size.toDouble() / sampleRate
}

object Wav {
    /** Reads PCM 8/16/24/32-bit or IEEE float WAV, mixing channels down to mono. */
    fun read(file: File): Audio = read(file.readBytes())

    fun read(bytes: ByteArray): Audio {
        val bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        require(String(bytes, 0, 4, Charsets.US_ASCII) == "RIFF" && String(bytes, 8, 4, Charsets.US_ASCII) == "WAVE") { "Not a WAV file" }
        var pos = 12
        var format = 1
        var channels = 1
        var rate = 24000
        var bits = 16
        var dataStart = -1
        var dataLen = 0
        while (pos + 8 <= bytes.size) {
            val id = String(bytes, pos, 4, Charsets.US_ASCII)
            val len = bb.getInt(pos + 4)
            val body = pos + 8
            when (id) {
                "fmt " -> {
                    format = bb.getShort(body).toInt() and 0xffff
                    channels = bb.getShort(body + 2).toInt()
                    rate = bb.getInt(body + 4)
                    bits = bb.getShort(body + 14).toInt()
                    if (format == 0xFFFE && len >= 26) format = bb.getShort(body + 24).toInt() and 0xffff
                }
                "data" -> {
                    dataStart = body
                    dataLen = min(if (len < 0) Int.MAX_VALUE else len, bytes.size - body)
                }
            }
            if (dataStart >= 0) break
            pos = body + len + (len and 1)
        }
        require(dataStart >= 0) { "WAV has no data chunk" }
        val bytesPerSample = bits / 8
        val frames = dataLen / (bytesPerSample * channels)
        val out = FloatArray(frames)
        for (f in 0 until frames) {
            var acc = 0f
            for (c in 0 until channels) {
                val p = dataStart + (f * channels + c) * bytesPerSample
                acc += when {
                    format == 3 && bits == 32 -> bb.getFloat(p)
                    format == 3 && bits == 64 -> bb.getDouble(p).toFloat()
                    bits == 8 -> ((bytes[p].toInt() and 0xff) - 128) / 128f
                    bits == 16 -> bb.getShort(p) / 32768f
                    bits == 24 -> ((bytes[p].toInt() and 0xff) or ((bytes[p + 1].toInt() and 0xff) shl 8) or (bytes[p + 2].toInt() shl 16)) / 8388608f
                    bits == 32 -> bb.getInt(p) / 2147483648f
                    else -> error("Unsupported WAV format $format/$bits")
                }
            }
            out[f] = acc / channels
        }
        return Audio(out, rate)
    }

    fun write(file: File, audio: Audio) {
        file.parentFile?.mkdirs()
        file.outputStream().buffered().use { write(it, audio) }
    }

    fun write(os: OutputStream, audio: Audio) {
        val pcm = toPcm16(audio.samples)
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
        header.put("RIFF".toByteArray()); header.putInt(36 + pcm.size); header.put("WAVE".toByteArray())
        header.put("fmt ".toByteArray()); header.putInt(16); header.putShort(1); header.putShort(1)
        header.putInt(audio.sampleRate); header.putInt(audio.sampleRate * 2); header.putShort(2); header.putShort(16)
        header.put("data".toByteArray()); header.putInt(pcm.size)
        os.write(header.array())
        os.write(pcm)
    }

    fun toPcm16(samples: FloatArray, offset: Int = 0, length: Int = samples.size - offset): ByteArray {
        val out = ByteArray(length * 2)
        for (i in 0 until length) {
            val v = (samples[offset + i].coerceIn(-1f, 1f) * 32767f).roundToInt()
            out[2 * i] = (v and 0xff).toByte()
            out[2 * i + 1] = ((v shr 8) and 0xff).toByte()
        }
        return out
    }
}

object AudioOps {
    /** Band-limited (windowed-sinc) resampling between arbitrary rates. */
    fun resample(input: FloatArray, fromRate: Int, toRate: Int): FloatArray {
        if (fromRate == toRate || input.isEmpty()) return input.copyOf()
        val ratio = toRate.toDouble() / fromRate
        val outLen = (input.size * ratio).roundToInt()
        val out = FloatArray(outLen)
        val cutoff = min(1.0, ratio) * 0.97
        val halfTaps = 24
        val support = halfTaps / cutoff
        for (i in 0 until outLen) {
            val center = i / ratio
            val lo = max(0, kotlin.math.ceil(center - support).toInt())
            val hi = min(input.size - 1, kotlin.math.floor(center + support).toInt())
            var acc = 0.0
            var norm = 0.0
            for (j in lo..hi) {
                val x = (j - center) * cutoff
                val sinc = if (abs(x) < 1e-9) 1.0 else sin(PI * x) / (PI * x)
                val w = 0.5 * (1 + cos(PI * (j - center) / support)) // Hann window
                val k = sinc * w
                acc += input[j] * k
                norm += k
            }
            out[i] = if (norm > 1e-9) (acc / norm).toFloat() else 0f
        }
        return out
    }

    /**
     * Shifts pitch (and formants, and tempo) by [semitones] by resampling, like playing a tape
     * faster or slower. On a voice prompt this makes the cloned speaker sound smaller or larger.
     */
    fun tapeShift(input: FloatArray, sampleRate: Int, semitones: Float): FloatArray {
        if (abs(semitones) < 0.01f) return input.copyOf()
        val factor = 2.0.pow(semitones / 12.0)
        return resample(input, sampleRate, (sampleRate / factor).roundToInt())
    }

    /** Trims leading/trailing silence below [thresholdDb] (relative to full scale). */
    fun trimSilence(input: FloatArray, sampleRate: Int, thresholdDb: Float = -45f, padMs: Int = 120): FloatArray {
        val thr = 10f.pow(thresholdDb / 20f)
        val win = sampleRate / 50
        fun rms(start: Int): Float {
            var s = 0.0
            val end = min(input.size, start + win)
            for (i in start until end) s += input[i] * input[i]
            return sqrt(s / max(1, end - start)).toFloat()
        }
        var a = 0
        while (a < input.size && rms(a) < thr) a += win
        var b = input.size
        while (b > a && rms(max(0, b - win)) < thr) b -= win
        if (a >= b) return input.copyOf()
        val pad = sampleRate * padMs / 1000
        return input.copyOfRange(max(0, a - pad), min(input.size, b + pad))
    }

    /** Peak-normalises to [peak] (no-op on silence). */
    fun normalize(input: FloatArray, peak: Float = 0.9f): FloatArray {
        var m = 0f
        for (v in input) m = max(m, abs(v))
        if (m < 1e-4f) return input.copyOf()
        val g = peak / m
        return FloatArray(input.size) { input[it] * g }
    }

    fun rmsDb(input: FloatArray): Float {
        if (input.isEmpty()) return -120f
        var s = 0.0
        for (v in input) s += v * v
        val r = sqrt(s / input.size)
        return (20 * kotlin.math.log10(max(r, 1e-6))).toFloat()
    }

    fun concat(parts: List<FloatArray>): FloatArray {
        val out = FloatArray(parts.sumOf { it.size })
        var p = 0
        for (a in parts) { a.copyInto(out, p); p += a.size }
        return out
    }
}
