package dev.pockettts.core

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** A host-side tensor: raw little-endian data plus dtype and shape. */
class RawTensor(val dtype: String, val shape: LongArray, val data: ByteBuffer) {
    val elementCount: Long get() = shape.fold(1L) { a, b -> a * b }

    fun floats(): FloatArray {
        require(dtype == "F32") { "Expected F32, got $dtype" }
        val fb = data.duplicate().order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
        return FloatArray(fb.remaining()).also { fb.get(it) }
    }

    fun longs(): LongArray = when (dtype) {
        "I64" -> data.duplicate().order(ByteOrder.LITTLE_ENDIAN).asLongBuffer().let { b -> LongArray(b.remaining()).also { b.get(it) } }
        "I32" -> data.duplicate().order(ByteOrder.LITTLE_ENDIAN).asIntBuffer().let { b -> LongArray(b.remaining()) { b.get(it).toLong() } }
        else -> error("Expected integer tensor, got $dtype")
    }

    companion object {
        fun ofFloats(shape: LongArray, values: FloatArray): RawTensor {
            val bb = ByteBuffer.allocate(values.size * 4).order(ByteOrder.LITTLE_ENDIAN)
            bb.asFloatBuffer().put(values)
            return RawTensor("F32", shape, bb)
        }
    }
}

/** Bits of the half-precision float nearest to [f]; Android has a built-in one, desktop Java 17 does not. */
internal fun floatToHalf(f: Float): Short {
    val bits = f.toRawBits()
    val sign = (bits ushr 16) and 0x8000
    val a = Math.abs(f)
    val h = when {
        f.isNaN() -> 0x7E00
        a >= 65520f -> 0x7C00 // rounds to infinity
        a < 6.1035156e-5f -> Math.rint(a * 16777216.0).toInt() // subnormal: multiples of 2^-24
        else -> {
            val m = bits and 0x7FFFFFFF
            val rounded = (m + 0x0FFF + ((m ushr 13) and 1)) ushr 13 // to nearest, ties to even
            rounded - (112 shl 10)
        }
    }
    return (sign or h).toShort()
}

/** Reader/writer for the `.safetensors` format (F32, F16, BF16, I64, I32 tensors). */
object Safetensors {
    private val json = Json { ignoreUnknownKeys = true }

    fun read(file: File): Map<String, RawTensor> = RandomAccessFile(file, "r").use { raf ->
        val bytes = ByteArray(raf.length().toInt())
        raf.readFully(bytes)
        read(bytes)
    }

    fun read(bytes: ByteArray): Map<String, RawTensor> {
        val bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        val headerLen = bb.getLong(0).toInt()
        val header = json.parseToJsonElement(String(bytes, 8, headerLen, Charsets.UTF_8)).jsonObject
        val base = 8 + headerLen
        val out = LinkedHashMap<String, RawTensor>()
        for ((name, v) in header) {
            if (name == "__metadata__") continue
            val o = v.jsonObject
            val dtype = o["dtype"]!!.jsonPrimitive.content
            val shape = o["shape"]!!.jsonArray.map { it.jsonPrimitive.long }.toLongArray()
            val offs = o["data_offsets"]!!.jsonArray.map { it.jsonPrimitive.long.toInt() }
            val slice = ByteBuffer.wrap(bytes, base + offs[0], offs[1] - offs[0]).slice().order(ByteOrder.LITTLE_ENDIAN)
            out[name] = toCanonical(dtype, shape, slice)
        }
        return out
    }

    /** Half-precision tensors are widened to F32 so the rest of the code only sees F32/I64. */
    private fun toCanonical(dtype: String, shape: LongArray, data: ByteBuffer): RawTensor = when (dtype) {
        "F16", "BF16" -> {
            val n = data.remaining() / 2
            val out = ByteBuffer.allocate(n * 4).order(ByteOrder.LITTLE_ENDIAN)
            val sb = data.duplicate().order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
            for (i in 0 until n) {
                val h = sb.get(i).toInt() and 0xffff
                out.putFloat(i * 4, if (dtype == "BF16") Float.fromBits(h shl 16) else halfToFloat(h))
            }
            RawTensor("F32", shape, out)
        }
        else -> RawTensor(dtype, shape, data)
    }

    private fun halfToFloat(h: Int): Float {
        val sign = (h ushr 15) and 1
        val exp = (h ushr 10) and 0x1f
        val mant = h and 0x3ff
        val v = when (exp) {
            0 -> mant / 1024f * Math.pow(2.0, -14.0).toFloat()
            0x1f -> if (mant == 0) Float.POSITIVE_INFINITY else Float.NaN
            else -> (1 + mant / 1024f) * Math.pow(2.0, (exp - 15).toDouble()).toFloat()
        }
        return if (sign == 1) -v else v
    }

    fun write(file: File, tensors: Map<String, RawTensor>, metadata: Map<String, String> = emptyMap()) {
        var offset = 0L
        val header = buildJsonObject {
            if (metadata.isNotEmpty()) putJsonObject("__metadata__") { metadata.forEach { (k, v) -> put(k, v) } }
            for ((name, t) in tensors) {
                val len = t.data.remaining().toLong()
                putJsonObject(name) {
                    put("dtype", t.dtype)
                    putJsonArray("shape") { t.shape.forEach { add(JsonPrimitive(it)) } }
                    putJsonArray("data_offsets") { add(JsonPrimitive(offset)); add(JsonPrimitive(offset + len)) }
                }
                offset += len
            }
        }
        var headerBytes = header.toString().toByteArray(Charsets.UTF_8)
        val pad = (8 - headerBytes.size % 8) % 8
        if (pad > 0) headerBytes += ByteArray(pad) { ' '.code.toByte() }
        file.parentFile?.mkdirs()
        val tmp = File(file.path + ".tmp")
        tmp.outputStream().buffered().use { os ->
            val lenBuf = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putLong(headerBytes.size.toLong())
            os.write(lenBuf.array())
            os.write(headerBytes)
            for (t in tensors.values) {
                val d = t.data.duplicate()
                val arr = ByteArray(d.remaining())
                d.get(arr)
                os.write(arr)
            }
        }
        if (file.exists()) file.delete()
        check(tmp.renameTo(file)) { "Could not write $file" }
    }

    @Suppress("unused")
    private fun JsonObject.str(k: String) = this[k]?.jsonPrimitive?.content
}

/** Minimal reader for little-endian float32 `.npy` files. */
object Npy {
    fun readFloats(file: File): Pair<LongArray, FloatArray> = readFloats(file.readBytes())

    fun readFloats(bytes: ByteArray): Pair<LongArray, FloatArray> {
        require(bytes.size > 10 && bytes[0] == 0x93.toByte() && String(bytes, 1, 5, Charsets.US_ASCII) == "NUMPY") { "Not a .npy file" }
        val major = bytes[6].toInt()
        val bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        val (hlen, hstart) = if (major == 1) (bb.getShort(8).toInt() and 0xffff) to 10 else bb.getInt(8) to 12
        val header = String(bytes, hstart, hlen, Charsets.ISO_8859_1)
        require(header.contains("'<f4'")) { "Only float32 little-endian npy is supported: $header" }
        require(!header.contains("'fortran_order': True")) { "Fortran-ordered npy not supported" }
        val shapeStr = Regex("'shape':\\s*\\(([^)]*)\\)").find(header)!!.groupValues[1]
        val shape = shapeStr.split(',').map { it.trim() }.filter { it.isNotEmpty() }.map { it.toLong() }.toLongArray()
        val data = ByteBuffer.wrap(bytes, hstart + hlen, bytes.size - hstart - hlen).slice().order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
        return shape to FloatArray(data.remaining()).also { data.get(it) }
    }
}
