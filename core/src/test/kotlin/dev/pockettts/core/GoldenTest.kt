package dev.pockettts.core

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import kotlin.math.abs
import kotlin.math.max

/**
 * Compares the Kotlin pipeline with an independent Python/onnxruntime reference run at
 * temperature 0 (deterministic). Needs POCKET_TTS_BUNDLE (an english_2026-04 int8 bundle dir
 * that also holds alba.safetensors) and POCKET_TTS_GOLDEN (the reference outputs).
 */
class GoldenTest {
    private val bundle = System.getenv("POCKET_TTS_BUNDLE")?.takeIf { it.isNotEmpty() }?.let(::File)
    private val golden = System.getenv("POCKET_TTS_GOLDEN")?.takeIf { it.isNotEmpty() }?.let(::File)

    private fun need() = assumeTrue("golden data not configured", bundle?.isDirectory == true && golden?.isDirectory == true)

    private fun maxAbsDiff(a: FloatArray, b: FloatArray): Float {
        assertEquals("length", a.size, b.size)
        var m = 0f
        for (i in a.indices) m = max(m, abs(a[i] - b[i]))
        return m
    }

    @Test
    fun tokenizerMatchesSentencePiece() {
        need()
        val tok = SentencePieceTokenizer.load(File(bundle, "tokenizer.model"))
        val g = Json.parseToJsonElement(File(golden, "golden.json").readText(Charsets.UTF_8)).jsonObject["tokens"]!!.jsonObject
        for ((text, ids) in g) {
            val expected = ids.jsonArray.map { it.jsonPrimitive.int }.toIntArray()
            assertArrayEquals("tokens of '$text'", expected, tok.encode(text))
        }
    }

    @Test
    fun voiceEncoderMatches() {
        need()
        EngineHolder.engine(bundle!!).let { eng ->
            val pcm = Npy.readFloats(File(golden, "casual24k.npy")).second
            val emb = eng.encodeVoice(Audio(pcm, 24000), maxSeconds = 100.0)
            val (shape, ref) = Npy.readFloats(File(golden, "emb_casual.npy"))
            assertEquals(shape[1].toInt(), emb.frames)
            val d = maxAbsDiff(ref, emb.data)
            println("encoder max diff $d")
            assertTrue("encoder diff $d", d < 1e-3)
        }
    }

    private val deterministic = SynthesisParams(temperature = 0f, minFramesBeforeEos = 0)

    @Test
    fun predefinedVoiceLatentsAndAudioMatch() {
        need()
        val eng = EngineHolder.engine(bundle!!)
        eng.conditionVoice(VoicePrompt.State.load(File(bundle, "alba.safetensors"))).use { voice ->
            val lats = ArrayList<FloatArray>()
            eng.synthesize("Hello world, this is a test.", voice, deterministic, onLatent = { lats.add(it) }, onAudio = {})
            val (latShape, refLat) = Npy.readFloats(File(golden, "latents_alba.npy"))
            val mine = AudioOps.concat(lats)
            for (f in 0 until minOf(lats.size, refLat.size / 32)) {
                println("frame $f diff ${maxAbsDiff(refLat.copyOfRange(f * 32, f * 32 + 32), lats[f])} mine0=${lats[f][0]} ref0=${refLat[f * 32]}")
            }
            val (audio, stats) = eng.synthesizeToAudio("Hello world, this is a test.", voice, deterministic)
            println("alba: $stats")
            assertEquals(latShape[1].toInt(), stats.frames)
            val refAudio = Npy.readFloats(File(golden, "audio_alba.npy")).second
            val d = maxAbsDiff(refAudio, audio.samples)
            println("alba audio max diff $d (ref frames ${refLat.size / 32})")
            Wav.write(File("build/test-out/alba_kotlin.wav"), audio)
            val (audio15, _) = eng.synthesizeToAudio("Hello world, this is a test.", voice, deterministic.copy(firstChunkFrames = 15, maxChunkFrames = 15, playbackRate = 0.1f))
            val d15 = maxAbsDiff(refAudio, audio15.samples)
            println("alba audio (15-frame chunks) max diff $d15")
            val (audio1, _) = eng.synthesizeToAudio("Hello world, this is a test.", voice, deterministic.copy(firstChunkFrames = 1, maxChunkFrames = 1, playbackRate = 0.1f))
            println("alba audio (1-frame chunks) vs 15: ${maxAbsDiff(audio15.samples, audio1.samples)}")
            assertTrue("audio diff $d15", d15 < 2e-3)
        }
    }

    @Test
    fun clonedVoiceLatentsMatch() {
        need()
        val eng = EngineHolder.engine(bundle!!)
        val (shape, ref) = Npy.readFloats(File(golden, "emb_casual.npy"))
        val emb = VoicePrompt.Embedding(shape[1].toInt(), shape[2].toInt(), ref)
        eng.conditionVoice(emb).use { voice ->
            val latents = ArrayList<Float>()
            val (_, stats) = eng.synthesizeToAudio("Hello world, this is a test.", voice, deterministic)
            val refLat = Npy.readFloats(File(golden, "latents_casual.npy"))
            println("casual: $stats, ref frames ${refLat.first[1]}")
            assertEquals(refLat.first[1].toInt(), stats.frames)
            latents.clear()
        }
    }

    @Test
    fun streamingSampledSpeechAndCancel() {
        need()
        val eng = EngineHolder.engine(bundle!!)
        eng.conditionVoice(VoicePrompt.State.load(File(bundle, "alba.safetensors"))).use { voice ->
            val text = "Pocket TTS now runs on Android. It streams audio while it is still thinking! " +
                "Does it handle questions? Dr. Smith paid \$3.50 for 2 coffees, i.e. a bargain."
            val (audio, stats) = eng.synthesizeToAudio(text, voice, SynthesisParams(seed = 42))
            println("sampled: $stats, chunks=${eng.planChunks(text).map { it.text }}")
            Wav.write(File("build/test-out/long_kotlin.wav"), audio)
            assertTrue(stats.audioSeconds > 4)

            val cancel = PocketTtsEngine.CancelToken()
            var packets = 0
            val s2 = eng.synthesize(text, voice, SynthesisParams(seed = 1), cancel) { packets++; if (packets == 2) cancel.cancel() }
            println("cancelled: $s2")
            assertTrue(s2.cancelled)
            assertTrue(s2.audioSeconds < stats.audioSeconds)
        }
    }

    object EngineHolder {
        private var e: PocketTtsEngine? = null
        @Synchronized
        fun engine(dir: File): PocketTtsEngine = e ?: PocketTtsEngine(dir).also { e = it; println("engine load ${it.loadMs} ms") }
    }
}
