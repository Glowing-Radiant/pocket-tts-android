package dev.pockettts.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CancellationException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

class BackgroundPassesTest {
    private fun CountDownLatch.arrive() = assertTrue("timed out", await(10, TimeUnit.SECONDS))
    private fun waitFor(t: PocketTtsEngine.CancelToken) { while (!t.isCancelled) Thread.sleep(1) }

    @Test
    fun startsAgainAfterSpeechAndNeverRunsBesideIt() {
        val passes = BackgroundPasses()
        val owner = PocketTtsEngine.CancelToken()
        val tries = AtomicInteger()
        val speaking = AtomicBoolean()
        val overlapped = AtomicBoolean()
        val running = CountDownLatch(1)
        var result = 0
        val worker = thread {
            result = passes.run(owner) { pass ->
                if (speaking.get()) overlapped.set(true)
                val n = tries.incrementAndGet()
                if (n == 1) { running.countDown(); waitFor(pass) }
                n
            }
        }
        running.arrive()
        passes.whileSpeaking { speaking.set(true); Thread.sleep(150); speaking.set(false) }
        worker.join(10_000)
        assertEquals("the interrupted pass was not started again", 2, result)
        assertFalse(overlapped.get())
        assertFalse("speech must not cancel the whole job", owner.isCancelled)
    }

    @Test
    fun ownerCancelsForGood() {
        val passes = BackgroundPasses()
        val owner = PocketTtsEngine.CancelToken()
        val tries = AtomicInteger()
        assertThrows(CancellationException::class.java) {
            passes.run(owner) { pass -> tries.incrementAndGet(); owner.cancel(); waitFor(pass) }
        }
        assertEquals(1, tries.get())
    }

    @Test
    fun failuresAreNotRetried() {
        val passes = BackgroundPasses()
        assertThrows(IllegalStateException::class.java) { passes.run(PocketTtsEngine.CancelToken()) { error("broken") } }
        assertEquals("a failed pass is forgotten", 7, passes.run(PocketTtsEngine.CancelToken()) { 7 })
    }
}
