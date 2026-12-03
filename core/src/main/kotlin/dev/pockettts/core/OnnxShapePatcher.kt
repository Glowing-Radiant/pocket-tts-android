package dev.pockettts.core

import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer

/**
 * Rewrites a fixed dimension declared on an ONNX graph's inputs, outputs and value_info, in
 * place: only the two bytes of each matching varint change. The file is walked with small
 * positioned reads that skip over the weights, so the 100+ MB model is never loaded or copied
 * (and never memory-mapped, which on Windows would keep it locked).
 *
 * The Pocket TTS exports declare their KV cache with 1000 positions, yet the transformer graphs
 * only read that length through `Shape` ops. A sentence never needs more than ~500 positions,
 * so declaring a shorter cache gives bit-identical output with far less memory traffic per
 * frame: every step copies the whole cache through `ScatterND`.
 *
 * Patching is idempotent and resumable: an interrupted run leaves some dims at the old value,
 * which the next run finishes.
 */
object OnnxShapePatcher {
    /** Random-access bytes: an in-memory buffer or a file read through a small window. */
    private interface Bytes {
        val size: Int
        fun get(i: Int): Byte
        fun put(i: Int, v: Byte)
    }

    private class BufferBytes(val b: ByteBuffer) : Bytes {
        override val size get() = b.limit()
        override fun get(i: Int) = b.get(i)
        override fun put(i: Int, v: Byte) { b.put(i, v) }
    }

    private class FileBytes(val raf: RandomAccessFile) : Bytes {
        override val size = raf.length().toInt()
        private val window = ByteArray(4096)
        private var winStart = -1
        private var winLen = 0
        override fun get(i: Int): Byte {
            if (winStart < 0 || i < winStart || i >= winStart + winLen) {
                winStart = i
                raf.seek(i.toLong())
                winLen = maxOf(0, raf.read(window, 0, minOf(window.size, size - i)))
            }
            return window[i - winStart]
        }
        override fun put(i: Int, v: Byte) {
            raf.seek(i.toLong()); raf.write(v.toInt())
            if (winStart >= 0 && i >= winStart && i < winStart + winLen) window[i - winStart] = v
        }
    }

    /** Patches the model file in place. Returns how many dims were changed. */
    fun patchFile(file: File, from: Int, to: Int): Int =
        RandomAccessFile(file, "rw").use { raf -> patch(FileBytes(raf), from, to).also { if (it > 0) raf.fd.sync() } }

    /** Replaces every declared dim equal to [from] with [to]; both must be 2-byte varints. Returns the count. */
    fun patchDims(model: ByteArray, from: Int, to: Int): Int = patch(BufferBytes(ByteBuffer.wrap(model)), from, to)

    fun patchDims(b: ByteBuffer, from: Int, to: Int): Int = patch(BufferBytes(b), from, to)

    private fun patch(b: Bytes, from: Int, to: Int): Int {
        require(from in 128..16383 && to in 128..16383) { "Only 2-byte varint dims can be patched in place" }
        var count = 0
        forEachField(b, 0, b.size) { field, wire, start, end ->
            if (field == 7 && wire == 2) { // ModelProto.graph
                forEachField(b, start, end) { gf, gw, gs, ge ->
                    if ((gf == 11 || gf == 12 || gf == 13) && gw == 2) count += patchValueInfo(b, gs, ge, from, to)
                }
            }
        }
        return count
    }

    private fun patchValueInfo(b: Bytes, s: Int, e: Int, from: Int, to: Int): Int {
        var n = 0
        forEachField(b, s, e) { f, w, ts, te -> // ValueInfoProto.type
            if (f == 2 && w == 2) forEachField(b, ts, te) { tf, tw, tts, tte -> // TypeProto.tensor_type
                if (tf == 1 && tw == 2) forEachField(b, tts, tte) { sf, sw, ss, se -> // Tensor.shape
                    if (sf == 2 && sw == 2) forEachField(b, ss, se) { df, dw, ds, de -> // TensorShapeProto.dim
                        if (df == 1 && dw == 2) forEachField(b, ds, de) { vf, vw, vs, _ -> // Dimension.dim_value
                            if (vf == 1 && vw == 0) {
                                val (v, end) = readVarint(b, vs)
                                if (v == from.toLong() && end == vs + 2) {
                                    b.put(vs, ((to and 0x7f) or 0x80).toByte())
                                    b.put(vs + 1, (to ushr 7).toByte())
                                    n++
                                }
                            }
                        }
                    }
                }
            }
        }
        return n
    }

    /** Calls [fn] with (field, wireType, payloadStart, payloadEnd) for each field in [start, end). */
    private fun forEachField(b: Bytes, start: Int, end: Int, fn: (Int, Int, Int, Int) -> Unit) {
        var p = start
        while (p < end) {
            val (key, afterKey) = readVarint(b, p)
            val field = (key ushr 3).toInt()
            val wire = (key and 7).toInt()
            p = afterKey
            when (wire) {
                0 -> { val (_, q) = readVarint(b, p); fn(field, wire, p, q); p = q }
                1 -> { fn(field, wire, p, p + 8); p += 8 }
                2 -> { val (len, q) = readVarint(b, p); val e = q + len.toInt(); fn(field, wire, q, e); p = e }
                5 -> { fn(field, wire, p, p + 4); p += 4 }
                else -> error("Unsupported protobuf wire type $wire at $p")
            }
        }
    }

    private fun readVarint(b: Bytes, start: Int): Pair<Long, Int> {
        var p = start
        var r = 0L
        var shift = 0
        while (true) {
            val x = b.get(p++).toInt() and 0xff
            r = r or ((x and 0x7f).toLong() shl shift)
            if (x and 0x80 == 0) return r to p
            shift += 7
        }
    }
}
