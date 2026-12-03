package dev.pockettts.android.data

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/** Plain HTTPS downloads with resume (Range) and progress, into `<dest>.part` then renamed. */
object Downloader {
    private const val USER_AGENT = "PocketTTS-Android/0.1"

    fun open(url: String, rangeFrom: Long = 0): HttpURLConnection {
        var current = URL(url)
        repeat(6) {
            val c = current.openConnection() as HttpURLConnection
            c.instanceFollowRedirects = false
            c.connectTimeout = 20_000
            c.readTimeout = 60_000
            c.setRequestProperty("User-Agent", USER_AGENT)
            if (rangeFrom > 0) c.setRequestProperty("Range", "bytes=$rangeFrom-")
            val code = c.responseCode
            if (code in 300..399) {
                val loc = c.getHeaderField("Location") ?: throw IOException("Redirect without location")
                c.disconnect()
                current = URL(current, loc)
            } else {
                return c
            }
        }
        throw IOException("Too many redirects for $url")
    }

    fun fetchText(url: String): String {
        val c = open(url)
        try {
            if (c.responseCode !in 200..299) throw IOException("HTTP ${c.responseCode} for $url")
            return c.inputStream.bufferedReader().readText()
        } finally {
            c.disconnect()
        }
    }

    /** Downloads [url] to [dest]; [onBytes] receives the number of new bytes as they arrive. */
    suspend fun download(url: String, dest: File, onBytes: (Long) -> Unit) {
        if (dest.exists()) return
        dest.parentFile?.mkdirs()
        val part = File(dest.path + ".part")
        var have = if (part.exists()) part.length() else 0L
        if (have > 0) onBytes(have)
        val c = open(url, have)
        try {
            val code = c.responseCode
            if (code == 416) { // already complete
                part.renameTo(dest); return
            }
            if (code !in 200..299) throw IOException("HTTP $code for ${dest.name}")
            if (code == 200 && have > 0) { // server ignored Range: restart
                onBytes(-have); have = 0
                part.delete()
            }
            c.inputStream.use { input ->
                FileOutputStream(part, have > 0).use { out ->
                    val buf = ByteArray(256 * 1024)
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        onBytes(n.toLong())
                    }
                }
            }
        } finally {
            c.disconnect()
        }
        if (!part.renameTo(dest)) throw IOException("Could not move ${part.name}")
    }
}
