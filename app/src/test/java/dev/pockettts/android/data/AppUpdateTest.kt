package dev.pockettts.android.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AppUpdateTest {
    private fun release(tag: String, body: String? = "Notes of $tag", more: String = "", assets: String = apks(tag)) =
        """{"tag_name": "$tag", "name": "Whatever", "body": ${body?.let { "\"$it\"" }}, "author": {"login": "x"}, $more "assets": [$assets]}"""

    /** As the release workflow attaches them. */
    private fun apks(tag: String) = listOf("pocket-tts-android.apk", "pocket-tts-android-$tag.apk.sha256", "pocket-tts-android-$tag.apk").joinToString {
        """{"name": "$it", "size": 83, "state": "uploaded", "digest": "sha256:ab", "browser_download_url": "https://github.com/$it"}"""
    }

    private fun find(installed: String, vararg releases: String) = AppUpdate.newerThan(installed, releases.joinToString(prefix = "[", postfix = "]"))

    @Test fun showsTheNotesOfEveryVersionSinceTheInstalledOne() {
        val u = find("0.2.0", release("v0.2.1"), release("v0.10.0"), release("v0.2.0"), release("v0.9.0", body = null), release("v0.1.1"))!!
        assertEquals("0.10.0", u.version)
        assertEquals("https://github.com/pocket-tts-android-v0.10.0.apk", u.apkUrl)
        assertEquals(83L to "ab", u.apkBytes to u.sha256)
        assertEquals(listOf("0.10.0" to "Notes of v0.10.0", "0.9.0" to "", "0.2.1" to "Notes of v0.2.1"), u.notes.map { it.version to it.text })
    }

    @Test fun offersNothingThatCannotBeInstalledYet() {
        assertNull(find("0.2.0"))
        assertNull(find("0.2.0", release("v0.2.0"), release("v0.1.1")))
        assertNull(find("0.2.0", release("v0.3.0", more = "\"draft\": true,"), release("v0.4.0", more = "\"prerelease\": true,"), release("nightly")))
        assertNull("the APK is still being built", find("0.2.0", release("v0.3.0", assets = "")))
        assertNull(find("0.2.0", release("v0.3.0", assets = """{"name": "a.apk", "size": 1, "state": "starter", "browser_download_url": "https://x/a.apk"}""")))
        assertNull("not a version", find("", release("v0.3.0")))
    }

    @Test fun comparesVersionsAsNumbers() {
        fun c(a: String, b: String) = AppUpdate.compare(AppUpdate.version(a)!!, AppUpdate.version(b)!!)
        assertTrue(c("v0.10.0", "0.9.9") > 0)
        assertEquals(0, c("1.0", "v1.0.0"))
        assertTrue(c("1.0.1", "1.0") > 0)
        assertEquals(0, c("0.2.0-debug", "0.2.0"))
        assertNull(AppUpdate.version("models-2026"))
    }
}
