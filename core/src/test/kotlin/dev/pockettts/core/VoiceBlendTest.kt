package dev.pockettts.core

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random

class VoiceBlendTest {
    private val dim = 32

    /** A voice saying sounds 0, 1, 2…, each for as many frames as [durations] says, all shifted by the speaker's own [offset]. */
    private fun speaker(durations: List<Int>, offset: Float): VoicePrompt.Embedding {
        val frames = durations.flatMapIndexed { sound, n -> List(n) { sound } }
        return VoicePrompt.Embedding(frames.size, dim, FloatArray(frames.size * dim) { sound(frames[it / dim])[it % dim] + offset })
    }

    private fun sound(n: Int) = Random(100L + n).let { r -> FloatArray(dim) { r.nextGaussian().toFloat() } }

    private val fast = listOf(2, 1, 6, 2, 1, 3)
    private val slow = listOf(5, 4, 1, 1, 6, 5)
    private val a = speaker(fast, 0.5f)
    private val b = speaker(slow, -0.5f)

    /** Mixing only the same sounds, the speakers' offsets blend and the sounds stay as they were. */
    @Test
    fun mixesTheSameSoundsHoweverLongEachVoiceHoldsThem() {
        for ((weight, durations) in listOf(0.25f to fast, 0.5f to fast, 0.75f to slow)) {
            val expected = speaker(durations, 0.5f - weight)
            val mix = VoicePrompt.Embedding.blend(a, b, weight)
            assertEquals("the heavier voice sets the timing", expected.frames, mix.frames)
            assertArrayEquals("$weight", expected.data, mix.data, 1e-4f)
        }
    }

    @Test
    fun allOfOneVoiceIsThatVoice() {
        assertArrayEquals(a.data, VoicePrompt.Embedding.blend(a, b, 0f).data, 0f)
        assertArrayEquals(b.data, VoicePrompt.Embedding.blend(a, b, 1f).data, 0f)
        assertArrayEquals(a.data, VoicePrompt.Embedding.blend(a, a, 0.4f).data, 1e-6f)
    }

    @Test
    fun alignmentCoversBothVoicesInOrder() {
        val path = VoicePrompt.Embedding.align(a, b)
        assertEquals(0 to 0, path.first())
        assertEquals(a.frames - 1 to b.frames - 1, path.last())
        assertTrue(path.zipWithNext().all { (p, q) -> q.first - p.first in 0..1 && q.second - p.second in 0..1 && p != q })
    }

    @Test
    fun silenceDoesNotBreakIt() {
        val silent = VoicePrompt.Embedding(3, dim, FloatArray(3 * dim))
        assertTrue(VoicePrompt.Embedding.blend(a, silent, 0.5f).data.all { it.isFinite() })
    }
}
