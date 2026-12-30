package dev.pockettts.android

import android.app.UiAutomation
import android.content.Intent
import android.util.Log
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.pockettts.android.data.Catalog
import dev.pockettts.android.ui.MainActivity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeFalse
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** The Models tab as a screen reader gets it: offering an update, and choosing between models of one language. */
@RunWith(AndroidJUnit4::class)
class ModelsOnDeviceTest {
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val app get() = inst.targetContext.applicationContext as PocketApp

    @Test
    fun offersUpdatesAndChoices() {
        assumeFalse("German is the user's own", app.models.isInstalled("german"))
        assumeTrue(app.models.isInstalled("hindi") && app.models.isInstalled("indic"))
        // Looks like a German from 0.1. It is never loaded, and the update is not started.
        val marker = File(app.storage.boot("models/german").apply { mkdirs() }, ".complete")
        marker.writeText("1")
        app.models.refresh()
        val ui = inst.getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)
        val activity = inst.startActivitySync(
            Intent(Intent.ACTION_MAIN).setClass(app, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK),
        )
        inst.runOnMainSync { activity.setShowWhenLocked(true); activity.setTurnScreenOn(true) }
        try {
            click(ui, "Models")
            assertNotNull(waitFor(ui, "English (December 2026)"))
            // Only what is on the screen can be read, so go through the page. What repeats is the overlap of two screens.
            val lines = LinkedHashSet<String>()
            val choices = LinkedHashMap<String, Boolean>() // the title of the card, and whether it is chosen for Hindi
            var update = false
            for (page in 0 until 40) {
                Thread.sleep(400)
                val root = ui.rootInActiveWindow
                val here = ArrayList<String>()
                outline(root, 0, here)
                lines += here.map { it.trim() }
                update = update || find(root, "Update") != null
                for (n in all(root, "Android uses this for Hindi")) choices[if (find(card(n), "Indian languages") != null) "indic" else "hindi"] = on(n)
                if (!scrollable(root)!!.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)) break
            }
            lines.forEach { Log.i("ModelsOnDeviceTest", it) }
            assertTrue("no update offered", update)
            assertTrue(lines.any { "Indian languages" in it })

            // One radio button per model that speaks Hindi, and exactly one of them chosen.
            val chosen = Catalog.preferred(app.models.installed().filter { it.localeFor("hi") != null }, app.prefs.bundleForLanguage("hi"), "hi")!!
            assertEquals(listOf("hindi", "indic").associateWith { it == chosen.id }, choices.toMap())
        } finally {
            inst.runOnMainSync { activity.finish() }
            app.models.delete("german")
        }
        assertTrue("german" !in app.models.updates.value)
    }

    private fun all(n: AccessibilityNodeInfo?, text: String): List<AccessibilityNodeInfo> =
        if (n == null) emptyList() else (if (n.text?.toString() == text) listOf(n) else emptyList()) + (0 until n.childCount).flatMap { all(n.getChild(it), text) }

    /** The nearest parent that also says how much space the model takes. */
    private fun card(n: AccessibilityNodeInfo): AccessibilityNodeInfo {
        var at = n
        while (at.parent != null && !says(at, "layers · ")) at = at.parent
        return at
    }

    private fun says(n: AccessibilityNodeInfo?, part: String): Boolean =
        n != null && (n.text?.contains(part) == true || (0 until n.childCount).any { says(n.getChild(it), part) })

    private fun scrollable(n: AccessibilityNodeInfo?): AccessibilityNodeInfo? =
        if (n == null || n.isScrollable) n else (0 until n.childCount).firstNotNullOfOrNull { scrollable(n.getChild(it)) }

    private fun on(n: AccessibilityNodeInfo): Boolean {
        var at: AccessibilityNodeInfo? = n
        while (at != null && !at.isCheckable && !at.isClickable) at = at.parent
        return at!!.isChecked || at.isSelected
    }
}
