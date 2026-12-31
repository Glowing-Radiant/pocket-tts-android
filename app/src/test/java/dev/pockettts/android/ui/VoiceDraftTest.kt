package dev.pockettts.android.ui

import dev.pockettts.android.data.VoiceOrigin
import dev.pockettts.core.Audio
import dev.pockettts.core.VoicePrompt
import org.junit.Assert.assertEquals
import org.junit.Test

class VoiceDraftTest {
    private fun summary(note: String) =
        VoiceDraft("english", Audio(FloatArray(48_000), 24_000), VoicePrompt.Embedding(3, 2, FloatArray(6)), VoiceOrigin.BLEND, note).summary

    @Test
    fun theNoteOfABlendIsShownAsItIs() {
        val note = "Alba 50% + Marius 50%"
        assertEquals("3 frames from ${"%.1f".format(2.0)} s of audio · $note", summary(note))
    }

    @Test
    fun aVoiceNameMayLookLikeAFormat() {
        assertEquals("3 frames from ${"%.1f".format(2.0)} s of audio · from 100% %s %d, -3.0 st", summary("from 100% %s %d, -3.0 st"))
    }
}
