package dev.pockettts.android.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class AppStorageTest {
    @get:Rule val tmp = TemporaryFolder()
    private lateinit var boot: File
    private lateinit var priv: File
    private var unlocked = true
    private lateinit var storage: AppStorage

    @Before fun setUp() {
        boot = tmp.newFolder("boot"); priv = tmp.newFolder("private")
        storage = AppStorage(boot, { check(unlocked) { "private storage touched while locked" }; priv }, { unlocked })
    }

    private fun write(root: File, path: String, text: String) =
        File(root, path).apply { parentFile!!.mkdirs(); writeText(text) }

    @Test fun lockedStorageNeverTouchesPrivateFiles() {
        unlocked = false
        write(priv, "models/a/x", "old")
        assertFalse(storage.locate("models/a/x").exists())
        storage.delete("models/a")
        assertTrue(File(priv, "models/a/x").exists())
        assertFalse(storage.isUnlocked)
        unlocked = true
        assertEquals("old", storage.locate("models/a/x").readText())
    }

    @Test fun copyKeepsTheOriginalUntilItIsDropped() {
        write(priv, "models/a/x", "weights"); write(priv, "models/a/sub/y", "more"); write(priv, "models/a/.complete", "1")
        assertTrue(storage.copyToBoot("models/a"))
        assertEquals("weights", File(boot, "models/a/x").readText())
        assertEquals("more", File(boot, "models/a/sub/y").readText())
        assertTrue(File(priv, "models/a/x").exists())
        assertEquals(File(boot, "models/a/x"), storage.locate("models/a/x"))
        assertFalse("a second copy is not needed", storage.copyToBoot("models/a"))
        assertTrue(storage.dropCopied("models/a"))
        assertFalse(File(priv, "models/a").exists())
        assertEquals("weights", storage.locate("models/a/x").readText())
    }

    @Test fun incompleteCopyIsNeverDropped() {
        write(priv, "models/a/x", "weights"); write(boot, "models/a/x", "wei")
        assertFalse(storage.dropCopied("models/a"))
        assertTrue(File(priv, "models/a/x").exists())
        write(priv, "models/b/x", "only here")
        assertFalse(storage.dropCopied("models/b"))
        assertTrue(File(priv, "models/b/x").exists())
    }

    @Test fun leftoversOfAnInterruptedCopyAreReplaced() {
        write(priv, "models/a/x", "weights"); write(boot, ".moving/models_a/stale", "junk")
        assertTrue(storage.copyToBoot("models/a"))
        assertEquals(listOf("x"), File(boot, "models/a").list()!!.toList())
        assertFalse(File(boot, ".moving/models_a").exists())
    }

    @Test fun singleFilesMoveToo() {
        write(priv, "voices/builtin/a/alba.safetensors", "voice")
        assertTrue(storage.copyToBoot("voices/builtin/a/alba.safetensors"))
        assertTrue(storage.dropCopied("voices/builtin/a/alba.safetensors"))
        assertEquals("voice", storage.locate("voices/builtin/a/alba.safetensors").readText())
    }

    @Test fun deleteRemovesBothCopies() {
        write(priv, "models/a/x", "1"); write(boot, "models/a/x", "1")
        storage.delete("models/a")
        assertFalse(storage.locate("models/a/x").exists())
    }

    @Test fun mirrorReplacesTheFile() {
        val src = write(priv, "voices/custom/1/emb", "new print")
        write(boot, "voices/boot-custom/m/1", "old")
        storage.mirrorToBoot(src, "voices/boot-custom/m/1")
        assertEquals("new print", File(boot, "voices/boot-custom/m/1").readText())
        assertEquals(1, File(boot, "voices/boot-custom/m").list()!!.size)
    }
}
