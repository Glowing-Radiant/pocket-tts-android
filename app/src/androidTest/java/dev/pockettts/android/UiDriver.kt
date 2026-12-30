package dev.pockettts.android

import android.app.UiAutomation
import android.view.accessibility.AccessibilityNodeInfo
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue

// Using the app through what it tells screen readers.

internal fun waitFor(ui: UiAutomation, text: String, ms: Long = 10_000): AccessibilityNodeInfo? {
    val end = System.currentTimeMillis() + ms
    while (System.currentTimeMillis() < end) {
        find(ui.rootInActiveWindow, text)?.let { return it }
        Thread.sleep(150)
    }
    return null
}

/** The part of the screen that says exactly [text]. */
internal fun find(n: AccessibilityNodeInfo?, text: String): AccessibilityNodeInfo? {
    if (n == null) return null
    if (n.text?.toString() == text || n.contentDescription?.toString() == text) return n
    for (i in 0 until n.childCount) find(n.getChild(i), text)?.let { return it }
    return null
}

internal fun click(ui: UiAutomation, text: String, ms: Long = 10_000) {
    var n = waitFor(ui, text, ms)
    assertNotNull("no $text", n)
    while (n != null && !n.isClickable) n = n.parent
    assertTrue("$text cannot be pressed", n!!.performAction(AccessibilityNodeInfo.ACTION_CLICK))
}

internal fun waitForEditable(ui: UiAutomation): AccessibilityNodeInfo? {
    fun editable(n: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
        if (n == null || n.isEditable) return n
        for (i in 0 until n.childCount) editable(n.getChild(i))?.let { return it }
        return null
    }
    repeat(60) { editable(ui.rootInActiveWindow)?.let { return it }; Thread.sleep(150) }
    return null
}

/** One line for everything on the screen that says something or can be used. */
internal fun outline(n: AccessibilityNodeInfo?, depth: Int, out: MutableList<String>) {
    if (n == null) return
    val said = listOfNotNull(n.contentDescription, n.text, n.stateDescription).joinToString(" / ") { it.toString().replace('\n', '~') }
    val flags = listOfNotNull(
        "click".takeIf { n.isClickable }, "heading".takeIf { n.isHeading }, "checked".takeIf { n.isChecked },
        "selected".takeIf { n.isSelected }, "disabled".takeIf { !n.isEnabled }, "slider".takeIf { n.rangeInfo != null },
    )
    val actions = n.actionList.mapNotNull { it.label }
    if (said.isNotEmpty() || flags.isNotEmpty()) out += "  ".repeat(depth.coerceAtMost(12)) + "$said $flags" + (if (actions.isEmpty()) "" else " actions=$actions")
    for (i in 0 until n.childCount) outline(n.getChild(i), depth + 1, out)
}
