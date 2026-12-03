package dev.pockettts.core

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Streaming speed and pitch changer for speech, after the pitch-synchronous overlap-add method
 * of Bill Cox's Sonic library (the one Android's own TTS stack uses): it finds the pitch period
 * and drops or repeats whole periods, so speech stays intelligible at 3-4x, as screen-reader
 * users need. Pitch changes are applied by time-stretching then resampling.
 */
class SpeechRateProcessor(private val sampleRate: Int) {
    var speed: Float = 1f
        set(v) { field = v.coerceIn(0.25f, 6f) }
    var pitch: Float = 1f
        set(v) { field = v.coerceIn(0.25f, 4f) }

    private val minPeriod = sampleRate / 400
    private val maxPeriod = sampleRate / 65
    private val maxRequired = 2 * maxPeriod
    private val skip = max(1, sampleRate / 4000)
    private val down = FloatArray(maxRequired / skip + 2)

    private var input = FloatArray(4096)
    private var numInput = 0
    private var output = FloatArray(4096)
    private var numOutput = 0
    private var remainingToCopy = 0
    private var prevPeriod = 0

    // Pitch resampler state (linear interpolation, streaming)
    private var resamplePos = 0.0
    private var resamplePrev = 0f
    private var hasPrev = false

    val isIdentity: Boolean get() = abs(speed - 1f) < 0.01f && abs(pitch - 1f) < 0.01f

    fun reset() {
        numInput = 0; numOutput = 0; remainingToCopy = 0; prevPeriod = 0
        resamplePos = 0.0; hasPrev = false
    }

    /** Feeds [samples]; returns whatever processed audio is ready. */
    fun process(samples: FloatArray): FloatArray {
        if (isIdentity && numInput == 0 && numOutput == 0) return samples
        append(samples)
        val stretch = speed / pitch
        if (abs(stretch - 1f) < 0.01f) {
            moveAllInputToOutput()
        } else {
            changeSpeed(stretch)
        }
        return drain()
    }

    /** Flushes the tail at the end of an utterance. */
    fun flush(): FloatArray {
        if (numInput > 0) {
            // Too short to find a pitch period: compress/stretch the tail linearly.
            val stretch = speed / pitch
            val n = max(0, (numInput / stretch).toInt())
            ensureOutput(n)
            for (i in 0 until n) {
                val src = i * stretch
                val a = src.toInt().coerceAtMost(numInput - 1)
                val b = min(a + 1, numInput - 1)
                val w = (src - a).toFloat()
                output[numOutput + i] = input[a] * (1 - w) + input[b] * w
            }
            numOutput += n
            numInput = 0
        }
        val out = drain()
        reset()
        return out
    }

    private fun drain(): FloatArray {
        val stretched = output.copyOf(numOutput)
        numOutput = 0
        return if (abs(pitch - 1f) < 0.01f) stretched else resampleForPitch(stretched)
    }

    /** Plays the stretched audio [pitch] times faster: raises pitch, restores duration. */
    private fun resampleForPitch(x: FloatArray): FloatArray {
        if (x.isEmpty()) return x
        val step = pitch.toDouble()
        val out = FloatArray(((x.size + 1) / step).toInt() + 2)
        var n = 0
        // Position is relative to the sample before x[0] (resamplePrev).
        while (true) {
            val p = resamplePos
            val i = kotlin.math.floor(p).toInt() // index into [prev, x...]
            if (i + 1 > x.size) break
            val a = if (i == 0) (if (hasPrev) resamplePrev else x[0]) else x[i - 1]
            val b = x[i]
            val w = (p - i).toFloat()
            out[n++] = a * (1 - w) + b * w
            resamplePos += step
        }
        resamplePos -= x.size
        resamplePrev = x[x.size - 1]
        hasPrev = true
        return out.copyOf(n)
    }

    private fun append(s: FloatArray) {
        if (numInput + s.size > input.size) input = input.copyOf(max(input.size * 2, numInput + s.size))
        s.copyInto(input, numInput)
        numInput += s.size
    }

    private fun ensureOutput(extra: Int) {
        if (numOutput + extra > output.size) output = output.copyOf(max(output.size * 2, numOutput + extra))
    }

    private fun moveAllInputToOutput() {
        ensureOutput(numInput)
        input.copyInto(output, numOutput, 0, numInput)
        numOutput += numInput
        numInput = 0
    }

    private fun changeSpeed(speed: Float) {
        if (numInput < maxRequired) return
        var pos = 0
        do {
            if (remainingToCopy > 0) {
                val n = min(maxRequired, remainingToCopy)
                ensureOutput(n)
                input.copyInto(output, numOutput, pos, pos + n)
                numOutput += n
                remainingToCopy -= n
                pos += n
            } else {
                val period = findPitchPeriod(pos)
                if (speed > 1f) {
                    val newSamples: Int
                    if (speed >= 2f) {
                        newSamples = (period / (speed - 1f)).toInt()
                    } else {
                        newSamples = period
                        remainingToCopy = (period * (2f - speed) / (speed - 1f)).toInt()
                    }
                    ensureOutput(newSamples)
                    overlapAdd(newSamples, numOutput, pos, pos + period)
                    numOutput += newSamples
                    pos += period + newSamples
                } else {
                    val newSamples: Int
                    if (speed < 0.5f) {
                        newSamples = (period * speed / (1f - speed)).toInt()
                    } else {
                        newSamples = period
                        remainingToCopy = (period * (2f * speed - 1f) / (1f - speed)).toInt()
                    }
                    ensureOutput(period + newSamples)
                    input.copyInto(output, numOutput, pos, pos + period)
                    overlapAdd(newSamples, numOutput + period, pos + period, pos)
                    numOutput += period + newSamples
                    pos += newSamples
                }
            }
        } while (pos + maxRequired <= numInput)
        // Remove consumed input
        input.copyInto(input, 0, pos, numInput)
        numInput -= pos
    }

    private fun overlapAdd(n: Int, outPos: Int, rampDown: Int, rampUp: Int) {
        if (n <= 0) return
        for (t in 0 until n) {
            output[outPos + t] = (input[rampDown + t] * (n - t) + input[rampUp + t] * t) / n
        }
    }

    /** AMDF pitch search: coarse on a 4 kHz copy, then refined at full rate. */
    private fun findPitchPeriod(pos: Int): Int {
        val minP = minPeriod / skip
        val maxP = maxPeriod / skip
        val count = maxRequired / skip
        for (i in 0 until count) {
            var s = 0f
            for (k in 0 until skip) s += input[pos + i * skip + k]
            down[i] = s / skip
        }
        var best = amdf(down, 0, minP, maxP)
        if (skip > 1) {
            best *= skip
            val lo = max(minPeriod, best - (skip shl 2))
            val hi = min(maxPeriod, best + (skip shl 2))
            best = amdf(input, pos, lo, hi)
        }
        // Prefer continuity with the previous period when the evidence is ambiguous.
        prevPeriod = best
        return best
    }

    private fun amdf(buf: FloatArray, start: Int, minP: Int, maxP: Int): Int {
        var bestPeriod = maxP
        var bestDiff = Float.MAX_VALUE
        for (period in minP..maxP) {
            var diff = 0f
            for (i in 0 until period) diff += abs(buf[start + i] - buf[start + i + period])
            // Normalise by period length (Sonic compares diff*bestPeriod < bestDiff*period)
            if (diff * bestPeriod < bestDiff * period) {
                bestDiff = diff
                bestPeriod = period
            }
        }
        return bestPeriod
    }
}
