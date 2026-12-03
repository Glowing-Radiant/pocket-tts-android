package dev.pockettts.core

import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File
import kotlin.math.PI
import kotlin.math.sin

class SpeechRateProcessorTest {
    private fun tone(sec: Double, hz: Double, sr: Int = 24000) = FloatArray((sec * sr).toInt()) { (0.5 * sin(2 * PI * hz * it / sr)).toFloat() }

    private fun zeroCrossHz(x: FloatArray, sr: Int): Double {
        var c = 0
        for (i in 1 until x.size) if ((x[i - 1] < 0) != (x[i] < 0)) c++
        return c / 2.0 / (x.size.toDouble() / sr)
    }

    private fun run(p: SpeechRateProcessor, x: FloatArray): FloatArray {
        val parts = ArrayList<FloatArray>()
        var i = 0
        while (i < x.size) { val n = minOf(1920 * 3, x.size - i); parts.add(p.process(x.copyOfRange(i, i + n))); i += n }
        parts.add(p.flush())
        return AudioOps.concat(parts)
    }

    @Test
    fun speedKeepsPitch() {
        for (speed in listOf(0.6f, 1.5f, 2f, 3.5f)) {
            val p = SpeechRateProcessor(24000).apply { this.speed = speed }
            val out = run(p, tone(3.0, 180.0))
            assertEquals("length at $speed", 3.0 / speed, out.size / 24000.0, 0.08)
            assertEquals("pitch at $speed", 180.0, zeroCrossHz(out, 24000), 6.0)
        }
    }

    @Test
    fun pitchKeepsDuration() {
        val p = SpeechRateProcessor(24000).apply { pitch = 1.25f }
        val out = run(p, tone(3.0, 160.0))
        assertEquals(3.0, out.size / 24000.0, 0.08)
        assertEquals(200.0, zeroCrossHz(out, 24000), 8.0)
    }

    @Test
    fun renderSpeechAtTalkBackRates() {
        val f = File("build/test-out/long_kotlin.wav")
        if (!f.exists()) return
        val a = Wav.read(f)
        for (speed in listOf(2f, 3f)) {
            val out = run(SpeechRateProcessor(24000).apply { this.speed = speed }, a.samples)
            Wav.write(File("build/test-out/long_x${speed.toInt()}.wav"), Audio(out, 24000))
        }
        val hi = run(SpeechRateProcessor(24000).apply { pitch = 1.3f; speed = 1.2f }, a.samples)
        Wav.write(File("build/test-out/long_pitch13_speed12.wav"), Audio(hi, 24000))
    }
}
