package dev.pockettts.android.data

import dev.pockettts.android.data.ReleaseText.Kind.BULLET
import dev.pockettts.android.data.ReleaseText.Kind.HEADING
import dev.pockettts.android.data.ReleaseText.Kind.PARAGRAPH
import dev.pockettts.android.data.ReleaseText.Span
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import java.io.File

class ReleaseTextTest {
    @Test fun readsHeadingsListsAndWrappedLines() {
        val blocks = ReleaseText.parse("First line\r\nwrapped.\r\n\r\n## Fixed ##\n* One\n  goes on\n- Two\n\nAfter\n1. Step\n2. Next\n<!-- hidden\n\nnote -->")
        assertEquals(
            listOf(PARAGRAPH to "First line wrapped.", HEADING to "Fixed", BULLET to "One goes on", BULLET to "Two", PARAGRAPH to "After", PARAGRAPH to "1. Step", PARAGRAPH to "2. Next"),
            blocks.map { it.kind to it.text },
        )
    }

    @Test fun readsStyles() {
        fun spans(s: String) = ReleaseText.parse(s).single().spans
        assertEquals(listOf(Span("Voices", bold = true), Span(" in "), Span("a.apk", code = true)), spans("**Voices** in `a.apk`"))
        assertEquals(listOf(Span("See "), Span("the README", url = "https://x.org/a#b"), Span(".")), spans("See [the README](https://x.org/a#b)."))
        assertEquals(listOf(Span("Log", bold = true), Span(": "), Span("https://x.org/a...b", url = "https://x.org/a...b")), spans("**Log**: https://x.org/a...b"))
        assertEquals("only web links open", listOf(Span("tap")), spans("[tap](intent://evil)"))
        assertEquals(listOf(Span("2 * 3 * 4")), spans("2 * 3 * 4"))
        assertEquals(emptyList<Any>(), ReleaseText.parse(" \n"))
    }

    /** What this repository really publishes leaves no markup behind. */
    @Test fun readsOurOwnReleaseNotes() {
        val files = File("../.github/release-notes").listFiles().orEmpty()
        assertFalse(files.isEmpty())
        for (f in files) for (b in ReleaseText.parse(f.readText())) assertFalse(b.text, Regex("""\*\*|`|]\(|^#|^\* """) in b.text)
    }
}
