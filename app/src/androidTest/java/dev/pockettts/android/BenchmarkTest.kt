package dev.pockettts.android

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.pockettts.core.EngineOptions
import dev.pockettts.core.PocketTtsEngine
import dev.pockettts.core.SynthesisParams
import dev.pockettts.core.VoicePrompt
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import kotlin.math.max

/**
 * Compares engine configurations on the phone, including simulated playback: how long a
 * listener would hear silence because audio arrived later than it was needed.
 */
@RunWith(AndroidJUnit4::class)
class BenchmarkTest {
    private val app get() = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as PocketApp
    private val bundle = "english_2026-04"
    private val text = "Pocket TTS now runs on Android. It streams audio while it is still thinking, so a screen reader can start " +
        "talking almost immediately. Settings, double tap to activate. You have three new messages from Alex. " +
        "The meeting has been moved to Thursday at four thirty in the afternoon."

    private fun out(line: String) {
        Log.i("BenchmarkTest", line)
        File(app.getExternalFilesDir(null), "bench.txt").appendText(line + "\n")
    }

    @Test
    fun compareConfigurations() {
        assumeTrue(app.models.isInstalled(bundle))
        app.engines.release()
        File(app.getExternalFilesDir(null), "bench.txt").delete()
        val configs = listOf(
            "OLD kv1000 spin, fixed batches" to (EngineOptions(kvCacheLength = 0, allowSpinning = true) to 12),
            "NEW kv512 nospin xnnpack, adaptive" to (EngineOptions(kvCacheLength = 512, decoderXnnpack = true) to 16),
            "NEW + lm3/dec3" to (EngineOptions(kvCacheLength = 512, decoderXnnpack = true, lmThreads = 3, decoderThreads = 3) to 16),
        )
        class Result(val speed: Double, val first: Long, val stall: Double, val lm: Double, val dec: Double)
        val engines = configs.map { (name, cfg) ->
            val eng = PocketTtsEngine(app.models.dir(bundle), cfg.first)
            val v = eng.conditionVoice(VoicePrompt.State.load(app.voices.builtinFile(bundle, "alba")))
            eng.synthesize("Warm up.", v, SynthesisParams(seed = 1), onAudio = {})
            Triple(name, eng, v)
        }
        val results = HashMap<String, MutableList<Result>>()
        repeat(3) { round ->
            for ((i, e) in engines.withIndex()) {
                val (name, eng, v) = e
                for (rate in listOf(1f, 2f)) {
                    val start = System.nanoTime()
                    var playEnd = 0.0
                    var stall = 0.0
                    var first = true
                    val st = eng.synthesize(text, v, SynthesisParams(seed = 7, maxChunkFrames = configs[i].second.second, playbackRate = rate), onAudio = { pcm ->
                        val t = (System.nanoTime() - start) / 1e9
                        if (first) { playEnd = t; first = false } else if (t > playEnd) stall += t - playEnd
                        playEnd = max(playEnd, t) + pcm.size / 24000.0 / rate
                    })
                    val f = st.frames.coerceAtLeast(1).toDouble()
                    results.getOrPut("$name @${rate}x") { ArrayList() }.add(Result(st.speedFactor, st.firstAudioMs, stall, st.lmMs / f, st.decodeMs / f))
                    out("round $round $name @${rate}x: ${"%.2f".format(st.speedFactor)}x, stall ${"%.2f".format(stall)} s")
                }
            }
        }
        for ((k, rs) in results) {
            fun <T : Comparable<T>> med(sel: (Result) -> T) = rs.map(sel).sorted()[rs.size / 2]
            out("MEDIAN $k: ${"%.2f".format(med { it.speed })}x realtime, first audio ${med { it.first }} ms, stalls ${"%.2f".format(med { it.stall })} s, lm ${"%.1f".format(med { it.lm })} dec ${"%.1f".format(med { it.dec })} ms/frame")
        }
        engines.forEach { (_, eng, v) -> v.close(); eng.close() }
    }
}
