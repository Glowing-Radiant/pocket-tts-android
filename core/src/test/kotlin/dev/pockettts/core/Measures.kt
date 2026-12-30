package dev.pockettts.core

import kotlin.math.sqrt

/** Size of the difference relative to [a]. */
internal fun distance(a: FloatArray, b: FloatArray): Double {
    var d = 0.0; var n = 0.0
    for (i in a.indices) { d += (a[i] - b[i]) * (a[i] - b[i]).toDouble(); n += a[i] * a[i].toDouble() }
    return sqrt(d / n)
}

/** Median pitch in Hz of the voiced parts, by autocorrelation. */
internal fun pitch(a: Audio): Double {
    val x = FloatArray(a.samples.size / 3) { a.samples[it * 3] } // 8 kHz
    val found = ArrayList<Double>()
    for (start in 0 until x.size - 640 step 160) {
        var best = 0.0; var lag = 0
        for (l in 20..114) { // 400 to 70 Hz
            var c = 0.0; var e1 = 1e-3; var e2 = 1e-3
            for (i in start until start + 400) { c += x[i] * x[i + l]; e1 += x[i] * x[i]; e2 += x[i + l] * x[i + l] }
            val r = c / sqrt(e1 * e2)
            if (r > best) { best = r; lag = l }
        }
        if (best > 0.8) found.add(8000.0 / lag)
    }
    return found.sorted()[found.size / 2]
}
