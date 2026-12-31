package dev.pockettts.android.data

import dev.pockettts.android.data.Updater.Phase
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** The updater against a small web server standing in for GitHub. */
class UpdaterTest {
    @get:Rule val tmp = TemporaryFolder()
    private val apk = ByteArray(700_000) { (it * 31).toByte() }
    private var digest = MessageDigest.getInstance("SHA-256").digest(apk).joinToString("") { "%02x".format(it) }
    private var status = 200
    private var tag = "v0.3.0"
    /** Ranges the app asked for, and where the server pauses until told to go on. */
    private val ranges = ArrayList<String?>()
    private var pause: CountDownLatch? = null
    private val halfway = CountDownLatch(1)
    private val pool = Executors.newCachedThreadPool()
    private val server = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
    private val base = "http://127.0.0.1:${server.localPort}"
    private val dir by lazy { File(tmp.root, "updates") }

    @Before fun serve() {
        pool.execute { while (true) { val s = runCatching { server.accept() }.getOrNull() ?: break; pool.execute { runCatching { s.use { answer(it) } } } } }
    }

    private fun answer(s: Socket) {
        val request = s.getInputStream().bufferedReader().let { r -> generateSequence { r.readLine() }.takeWhile { it.isNotEmpty() }.toList() }
        val out = s.getOutputStream()
        fun head(code: Int, length: Int) = out.write("HTTP/1.1 $code X\r\nContent-Length: $length\r\nConnection: close\r\n\r\n".toByteArray())
        if ("/apk" !in request[0]) {
            val body = """[{"tag_name": "$tag", "body": "New", "assets": [{"name": "app-$tag.apk", "size": ${apk.size}, "digest": "sha256:$digest", "browser_download_url": "$base/apk"}]}]""".toByteArray()
            head(status, body.size); out.write(body)
            return
        }
        val range = request.firstOrNull { it.startsWith("Range:") }?.substringAfter(": ")
        ranges.add(range)
        val from = range?.removePrefix("bytes=")?.removeSuffix("-")?.toInt() ?: 0
        head(if (from > 0) 206 else 200, apk.size - from)
        val p = pause
        val first = if (p != null) 300_000 else apk.size - from
        out.write(apk, from, first); out.flush()
        if (p != null) { halfway.countDown(); p.await(10, TimeUnit.SECONDS); out.write(apk, first, apk.size - first) }
    }

    @After fun stop() { pause?.countDown(); server.close(); pool.shutdownNow() }

    private fun updater(installed: String = "0.2.0") = Updater(installed, CoroutineScope(Dispatchers.Default), "$base/releases") { dir }
    private fun Job?.finish() = runBlocking { this@finish!!.join() }

    @Test fun findsDownloadsAndVerifies() {
        val u = updater()
        u.check().finish()
        assertEquals(Phase.AVAILABLE to "0.3.0", u.state.value.let { it.phase to it.update?.version })
        assertFalse("nothing is downloaded before the user agrees", dir.exists())
        u.download().finish()
        val s = u.state.value
        assertEquals(s.error, Phase.READY, s.phase)
        assertEquals(apk.size.toLong(), s.downloaded)
        assertArrayEquals(apk, s.apk!!.readBytes())
        assertNull("already there", u.download())
        s.apk!!.delete()
        u.download().finish()
        assertTrue("fetched again after Android cleared the cache", u.state.value.apk!!.exists())
    }

    @Test fun refusesADamagedFile() {
        digest = "00".repeat(32)
        val u = updater()
        u.check().finish()
        u.download().finish()
        assertEquals(Phase.AVAILABLE, u.state.value.phase)
        assertTrue(u.state.value.error!!, "damaged" in u.state.value.error!!)
        assertEquals(emptyList<File>(), dir.listFiles()!!.toList())
    }

    @Test fun carriesOnAfterACancelledDownload() {
        pause = CountDownLatch(1)
        val u = updater()
        u.check().finish()
        val first = u.download()!!
        assertTrue(halfway.await(10, TimeUnit.SECONDS))
        while (u.state.value.downloaded < 300_000) Thread.sleep(5)
        u.cancelDownload()
        assertEquals(Phase.AVAILABLE to null, u.state.value.let { it.phase to it.error })
        pause!!.countDown(); pause = null
        first.finish()
        u.download().finish()
        assertEquals(u.state.value.error, Phase.READY, u.state.value.phase)
        assertTrue("$ranges", ranges.size == 2 && ranges[1]!!.removePrefix("bytes=").removeSuffix("-").toInt() >= 300_000)
        assertArrayEquals(apk, u.state.value.apk!!.readBytes())
    }

    @Test fun removesWhatWasInstalled() {
        dir.mkdirs()
        File(dir, "pocket-tts-0.3.0.apk").writeText("installed by now")
        val u = updater("0.3.0")
        u.check().finish()
        assertEquals(Phase.UP_TO_DATE, u.state.value.phase)
        assertEquals(0, dir.list()!!.size)
    }

    @Test fun onlyReportsFailuresTheUserIsWaitingFor() {
        status = 403
        val u = updater()
        u.check(quiet = true).finish()
        assertEquals(Updater.State(), u.state.value)
        u.check().finish()
        assertTrue(u.state.value.error!!, "limiting" in u.state.value.error!!)
        server.close()
        u.check().finish()
        assertTrue(u.state.value.error!!, "online" in u.state.value.error!!)
    }
}
