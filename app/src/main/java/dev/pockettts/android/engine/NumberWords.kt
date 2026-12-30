package dev.pockettts.android.engine

import android.icu.text.MessageFormat
import dev.pockettts.core.NumberText
import java.util.Locale

/** Numbers as words, spelled by Android itself. */
object NumberWords {
    fun of(locale: Locale): NumberText {
        val digits = NumberText.digitNames(locale.language)
        val format by lazy { MessageFormat("{0,spellout}", locale) }
        return NumberText(locale.language, digits) { n ->
            // Not safe to share between threads. Digits in the result mean this Android has no words for them.
            synchronized(digits ?: locale) { format.format(arrayOf<Any>(n.toDouble())) }.takeIf { s -> s.none { it.isDigit() } }
        }
    }
}
