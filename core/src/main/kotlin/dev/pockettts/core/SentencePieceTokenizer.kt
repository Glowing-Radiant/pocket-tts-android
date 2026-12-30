package dev.pockettts.core

import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.PriorityQueue

/**
 * A self-contained SentencePiece tokenizer that reads the original `tokenizer.model` protobuf,
 * so no native sentencepiece library is needed. Supports both model types Pocket TTS models use:
 * *unigram* (Kyutai's) and *BPE* (community Indic/Indonesian models), byte fallback, and the
 * normalizer exactly as sentencepiece applies it, including precompiled `nmt_nfkc` char maps.
 */
class SentencePieceTokenizer private constructor(
    private val pieces: Array<String>,
    private val scores: FloatArray,
    private val types: IntArray,
    private val modelType: Int,
    private val normalizer: SpNormalizer,
    val unkId: Int,
    private val byteFallback: Boolean,
) {
    private class Node {
        var children: HashMap<Int, Node>? = null
        var id = -1
        fun child(cp: Int): Node = (children ?: HashMap<Int, Node>(4).also { children = it }).getOrPut(cp) { Node() }
        fun get(cp: Int): Node? = children?.get(cp)
    }

    private val root = Node()
    private val byteIds = IntArray(256) { -1 }
    private val unkScore: Float
    /** Pieces that can be produced by encoding (normal, user-defined, unused) -> id. */
    private val pieceIds = HashMap<String, Int>(pieces.size * 2)
    val vocabSize: Int get() = pieces.size

    init {
        var minScore = Float.MAX_VALUE
        for (i in pieces.indices) {
            val t = types[i]
            if (t == TYPE_NORMAL || t == TYPE_USER_DEFINED || t == TYPE_UNUSED) pieceIds.putIfAbsent(pieces[i], i)
            if (t == TYPE_NORMAL || t == TYPE_USER_DEFINED) {
                if (scores[i] < minScore) minScore = scores[i]
                var n = root
                val s = pieces[i]
                var k = 0
                while (k < s.length) {
                    val cp = s.codePointAt(k)
                    n = n.child(cp)
                    k += Character.charCount(cp)
                }
                n.id = i
            } else if (t == TYPE_BYTE) {
                val p = pieces[i]
                if (p.length == 6 && p.startsWith("<0x") && p.endsWith(">")) byteIds[p.substring(3, 5).toInt(16)] = i
            }
        }
        unkScore = (if (minScore == Float.MAX_VALUE) 0f else minScore) - UNK_PENALTY
    }

    /** Encodes [text] to token ids exactly like `SentencePieceProcessor.encode`. */
    fun encode(text: String): IntArray {
        if (text.isEmpty()) return IntArray(0)
        val norm = normalizer.normalize(text)
        if (norm.isEmpty()) return IntArray(0)
        val cps = norm.codePoints().toArray()
        return if (modelType == MODEL_BPE) encodeBpe(cps) else encodeUnigram(cps)
    }

    /** Whether [c] was in the training data, rather than being passed on as unknown or as raw bytes. */
    fun knows(c: Char): Boolean = encode("a${c}a").none { it == unkId || it in byteIds }

    private fun emitUnknown(cp: Int, out: MutableList<Int>) {
        if (byteFallback) {
            for (b in String(Character.toChars(cp)).toByteArray(Charsets.UTF_8)) {
                val bid = byteIds[b.toInt() and 0xff]
                out.add(if (bid >= 0) bid else unkId)
            }
        } else if (out.isEmpty() || out.last() != unkId) {
            // Like sentencepiece, a run of unknown characters becomes a single <unk>.
            out.add(unkId)
        }
    }

    /** Unigram: Viterbi over the piece lattice; unknown characters cost min-score − 10. */
    private fun encodeUnigram(cps: IntArray): IntArray {
        val n = cps.size
        val best = FloatArray(n + 1) { Float.NEGATIVE_INFINITY }
        val backStart = IntArray(n + 1) { -1 }
        val backId = IntArray(n + 1) { -1 } // -2 marks an unknown character
        best[0] = 0f
        for (i in 0 until n) {
            if (best[i] == Float.NEGATIVE_INFINITY) continue
            var node: Node? = root
            var j = i
            var singleCharMatched = false
            while (j < n) {
                node = node!!.get(cps[j]) ?: break
                j++
                val id = node.id
                if (id >= 0) {
                    if (j == i + 1) singleCharMatched = true
                    val s = best[i] + (if (types[id] == TYPE_USER_DEFINED) 0f else scores[id])
                    if (s > best[j]) { best[j] = s; backStart[j] = i; backId[j] = id }
                }
            }
            if (!singleCharMatched) {
                val s = best[i] + unkScore
                if (s > best[i + 1]) { best[i + 1] = s; backStart[i + 1] = i; backId[i + 1] = -2 }
            }
        }
        val revIds = ArrayList<Int>()
        val revStarts = ArrayList<Int>()
        var pos = n
        while (pos > 0) {
            revIds.add(backId[pos]); revStarts.add(backStart[pos]); pos = backStart[pos]
        }
        val out = ArrayList<Int>(revIds.size + 8)
        for (k in revIds.indices.reversed()) {
            val id = revIds[k]
            if (id >= 0) out.add(id) else emitUnknown(cps[revStarts[k]], out)
        }
        return out.toIntArray()
    }

    /**
     * BPE as in sentencepiece's bpe_model.cc: start from characters and repeatedly merge the
     * adjacent pair whose concatenation is the highest-scoring piece (leftmost on ties).
     */
    private fun encodeBpe(cps: IntArray): IntArray {
        val n = cps.size
        val sym = Array(n) { String(Character.toChars(cps[it])) }
        val prev = IntArray(n) { it - 1 }
        val next = IntArray(n) { if (it + 1 < n) it + 1 else -1 }

        class Pair(val left: Int, val right: Int, val score: Float, val len: Int)
        val agenda = PriorityQueue<Pair>(maxOf(1, n)) { a, b ->
            if (a.score != b.score) b.score.compareTo(a.score) else a.left.compareTo(b.left)
        }
        fun maybeAdd(l: Int, r: Int) {
            if (l < 0 || r < 0) return
            val merged = sym[l] + sym[r]
            val id = pieceIds[merged] ?: return
            agenda.add(Pair(l, r, scores[id], merged.length))
        }
        for (i in 0 until n - 1) maybeAdd(i, i + 1)
        while (agenda.isNotEmpty()) {
            val top = agenda.poll()
            val l = top.left
            val r = top.right
            // Skip stale entries: a side was merged away or changed since the pair was queued.
            if (sym[l].isEmpty() || sym[r].isEmpty() || next[l] != r || sym[l].length + sym[r].length != top.len) continue
            sym[l] = sym[l] + sym[r]
            sym[r] = ""
            next[l] = next[r]
            if (next[r] >= 0) prev[next[r]] = l
            maybeAdd(prev[l], l)
            maybeAdd(l, next[l])
        }
        val out = ArrayList<Int>()
        var i = 0
        while (i >= 0 && i < n) {
            val s = sym[i]
            if (s.isNotEmpty()) {
                val id = pieceIds[s]
                if (id != null) out.add(id) else s.codePoints().forEach { emitUnknown(it, out) }
            }
            i = next[i]
        }
        return out.toIntArray()
    }

    /** Decodes ids back to text (used for debugging and chunking diagnostics). */
    fun decode(ids: IntArray): String {
        val bytes = ByteArrayOutputStream()
        for (id in ids) {
            if (id < 0 || id >= pieces.size) continue
            when (types[id]) {
                TYPE_BYTE -> bytes.write(pieces[id].substring(3, 5).toInt(16))
                TYPE_CONTROL, TYPE_UNUSED -> {}
                TYPE_UNKNOWN -> bytes.write(" ⁇ ".toByteArray(Charsets.UTF_8))
                else -> bytes.write(pieces[id].replace(SPACE, ' ').toByteArray(Charsets.UTF_8))
            }
        }
        val s = bytes.toString(Charsets.UTF_8)
        return if (s.startsWith(" ")) s.substring(1) else s
    }

    fun piece(id: Int): String = pieces[id]

    companion object {
        private const val SPACE = '▁'
        private const val UNK_PENALTY = 10f
        const val MODEL_UNIGRAM = 1
        const val MODEL_BPE = 2
        const val TYPE_NORMAL = 1
        const val TYPE_UNKNOWN = 2
        const val TYPE_CONTROL = 3
        const val TYPE_USER_DEFINED = 4
        const val TYPE_UNUSED = 5
        const val TYPE_BYTE = 6

        fun load(file: File): SentencePieceTokenizer = fromModelProto(file.readBytes())

        /** Parses a serialized `sentencepiece.ModelProto`. */
        fun fromModelProto(data: ByteArray): SentencePieceTokenizer {
            val pieces = ArrayList<String>()
            val scores = ArrayList<Float>()
            val types = ArrayList<Int>()
            var modelType = MODEL_UNIGRAM
            var byteFallback = false
            var unkId = 0
            var addDummyPrefix = true
            var removeExtraWs = true
            var escapeWs = true
            var charsMap: ByteArray? = null
            Proto(data, 0, data.size).forEachField { field, wire, r ->
                when {
                    field == 1 && wire == 2 -> { // SentencePiece
                        var piece = ""
                        var score = 0f
                        var type = TYPE_NORMAL
                        r.message().forEachField { f, w, rr ->
                            when {
                                f == 1 && w == 2 -> piece = rr.string()
                                f == 2 && w == 5 -> score = rr.fixed32Float()
                                f == 3 && w == 0 -> type = rr.varint().toInt()
                                else -> rr.skip(w)
                            }
                        }
                        pieces.add(piece); scores.add(score); types.add(type)
                    }
                    field == 2 && wire == 2 -> r.message().forEachField { f, w, rr -> // TrainerSpec
                        when {
                            f == 3 && w == 0 -> modelType = rr.varint().toInt()
                            f == 35 && w == 0 -> byteFallback = rr.varint() != 0L
                            f == 40 && w == 0 -> unkId = rr.varint().toInt()
                            else -> rr.skip(w)
                        }
                    }
                    field == 3 && wire == 2 -> r.message().forEachField { f, w, rr -> // NormalizerSpec
                        when {
                            f == 2 && w == 2 -> charsMap = rr.bytes()
                            f == 3 && w == 0 -> addDummyPrefix = rr.varint() != 0L
                            f == 4 && w == 0 -> removeExtraWs = rr.varint() != 0L
                            f == 5 && w == 0 -> escapeWs = rr.varint() != 0L
                            else -> rr.skip(w)
                        }
                    }
                    else -> r.skip(wire)
                }
            }
            require(modelType == MODEL_UNIGRAM || modelType == MODEL_BPE) { "Unsupported SentencePiece model type $modelType" }
            require(pieces.isNotEmpty()) { "Tokenizer model has no pieces" }
            return SentencePieceTokenizer(
                pieces.toTypedArray(), scores.toFloatArray(), types.toIntArray(), modelType,
                SpNormalizer(charsMap?.takeIf { it.isNotEmpty() }, addDummyPrefix, removeExtraWs, escapeWs), unkId, byteFallback,
            )
        }
    }

    /** Minimal protobuf wire-format reader. */
    private class Proto(private val buf: ByteArray, private var pos: Int, private val end: Int) {
        fun forEachField(fn: (field: Int, wire: Int, reader: Proto) -> Unit) {
            while (pos < end) {
                val key = varint()
                fn((key ushr 3).toInt(), (key and 7).toInt(), this)
            }
        }

        fun varint(): Long {
            var result = 0L
            var shift = 0
            while (true) {
                val b = buf[pos++].toInt() and 0xff
                result = result or ((b and 0x7f).toLong() shl shift)
                if (b and 0x80 == 0) return result
                shift += 7
            }
        }

        fun fixed32Float(): Float {
            val v = ByteBuffer.wrap(buf, pos, 4).order(ByteOrder.LITTLE_ENDIAN).float
            pos += 4
            return v
        }

        fun bytes(): ByteArray {
            val len = varint().toInt()
            val b = buf.copyOfRange(pos, pos + len)
            pos += len
            return b
        }

        fun string(): String = String(bytes(), Charsets.UTF_8)

        fun message(): Proto {
            val len = varint().toInt()
            val p = Proto(buf, pos, pos + len)
            pos += len
            return p
        }

        fun skip(wire: Int) {
            when (wire) {
                0 -> varint()
                1 -> pos += 8
                2 -> { val len = varint().toInt(); pos += len }
                5 -> pos += 4
                else -> error("Unsupported protobuf wire type $wire")
            }
        }
    }
}

/**
 * sentencepiece's Normalizer: longest-match rewriting with the model's precompiled char map
 * (a darts-clone double-array trie over UTF-8, e.g. NFKC), then whitespace handling.
 */
internal class SpNormalizer(
    charsMap: ByteArray?,
    private val addDummyPrefix: Boolean,
    private val removeExtraWhitespaces: Boolean,
    private val escapeWhitespaces: Boolean,
) {
    private val trie: IntArray?
    private val pool: ByteArray?

    init {
        if (charsMap == null) {
            trie = null; pool = null
        } else {
            val bb = ByteBuffer.wrap(charsMap).order(ByteOrder.LITTLE_ENDIAN)
            val trieSize = bb.getInt(0)
            require(trieSize in 0..(charsMap.size - 4) && trieSize % 4 == 0) { "Bad precompiled charsmap" }
            trie = IntArray(trieSize / 4) { bb.getInt(4 + it * 4) }
            pool = charsMap.copyOfRange(4 + trieSize, charsMap.size)
        }
    }

    /** Returns (replacement bytes, consumed bytes) for the start of [s] at [pos]. */
    private fun normalizePrefix(s: ByteArray, pos: Int): Pair<ByteArray, Int> {
        if (trie != null) {
            // darts-clone commonPrefixSearch, keeping the longest match.
            var nodePos = 0
            var unit = trie[0]
            nodePos = nodePos xor offset(unit)
            var bestLen = 0
            var bestValue = -1
            var i = pos
            while (i < s.size) {
                val c = s[i].toInt() and 0xff
                if (c == 0) break
                nodePos = nodePos xor c
                if (nodePos !in trie.indices) break
                unit = trie[nodePos]
                if (label(unit) != c) break
                nodePos = nodePos xor offset(unit)
                if (hasLeaf(unit) && nodePos in trie.indices) {
                    bestLen = i - pos + 1
                    bestValue = value(trie[nodePos])
                }
                i++
            }
            if (bestLen > 0 && bestValue >= 0 && pool != null && bestValue < pool.size) {
                var e = bestValue
                while (e < pool.size && pool[e].toInt() != 0) e++
                return pool.copyOfRange(bestValue, e) to bestLen
            }
        }
        // No rule: pass one UTF-8 character through (malformed bytes become U+FFFD).
        val len = utf8Len(s, pos)
        return if (len > 0) s.copyOfRange(pos, pos + len) to len else "�".toByteArray(Charsets.UTF_8) to 1
    }

    private fun utf8Len(s: ByteArray, pos: Int): Int {
        val b = s[pos].toInt() and 0xff
        val n = when {
            b < 0x80 -> 1
            b in 0xC2..0xDF -> 2
            b in 0xE0..0xEF -> 3
            b in 0xF0..0xF4 -> 4
            else -> return 0
        }
        if (pos + n > s.size) return 0
        for (k in 1 until n) if ((s[pos + k].toInt() and 0xC0) != 0x80) return 0
        return n
    }

    fun normalize(text: String): String {
        val input = text.toByteArray(Charsets.UTF_8)
        val out = ByteArrayOutputStream(input.size + 16)
        val space = if (escapeWhitespaces) "▁".toByteArray(Charsets.UTF_8) else byteArrayOf(' '.code.toByte())
        var pos = 0
        // Skip leading whitespace.
        if (removeExtraWhitespaces) {
            while (pos < input.size) {
                val (sp, n) = normalizePrefix(input, pos)
                if (!(sp.size == 1 && sp[0] == ' '.code.toByte())) break
                pos += n
            }
        }
        if (pos >= input.size) return ""
        if (addDummyPrefix) out.write(space)
        var prevSpace = removeExtraWhitespaces
        while (pos < input.size) {
            val (sp0, n) = normalizePrefix(input, pos)
            var sp = sp0
            if (prevSpace) {
                var k = 0
                while (k < sp.size && sp[k] == ' '.code.toByte()) k++
                sp = sp.copyOfRange(k, sp.size)
            }
            if (sp.isNotEmpty()) {
                for (b in sp) if (b == ' '.code.toByte()) out.write(space) else out.write(b.toInt())
                prevSpace = sp.last() == ' '.code.toByte()
            }
            pos += n
            if (!removeExtraWhitespaces) prevSpace = false
        }
        var result = out.toString(Charsets.UTF_8)
        if (removeExtraWhitespaces) {
            val sp = String(space, Charsets.UTF_8)
            while (result.endsWith(sp)) result = result.dropLast(sp.length)
        }
        return result
    }

    private fun hasLeaf(u: Int) = ((u ushr 8) and 1) == 1
    private fun value(u: Int) = u and 0x7fffffff
    private fun label(u: Int) = u and (0x80000000.toInt() or 0xff)
    private fun offset(u: Int) = (u ushr 10) shl ((u and (1 shl 9)) ushr 6)
}
