package dev.pockettts.core

import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import kotlin.math.abs
import kotlin.math.max

/** Measures how much the decoded audio depends on the decoder chunk schedule. */
class DecoderChunkingTest {
    @Test
    fun chunkScheduleInvariance() {
        val dir = System.getenv("POCKET_TTS_BUNDLE_ALT")?.takeIf { it.isNotEmpty() }?.let(::File)
        assumeTrue(dir?.isDirectory == true)
        PocketTtsEngine(dir!!).use { eng ->
            eng.conditionVoice(VoicePrompt.State.load(File(dir, "alba.safetensors"))).use { v ->
                val p = SynthesisParams(temperature = 0f)
                fun run(first: Int, maxC: Int) = eng.synthesizeToAudio("Hello world, this is a test.", v, p.copy(firstChunkFrames = first, maxChunkFrames = maxC)).first.samples
                val a = run(15, 15)
                val b = run(1, 1)
                val c = run(2, 12)
                fun d(x: FloatArray, y: FloatArray): Float { var m = 0f; for (i in 0 until minOf(x.size, y.size)) m = max(m, abs(x[i] - y[i])); return m }
                println("decoder ${dir.name}: 15 vs 1 = ${d(a, b)}, 15 vs adaptive = ${d(a, c)}, sizes ${a.size} ${b.size} ${c.size}")
            }
        }
    }
}
