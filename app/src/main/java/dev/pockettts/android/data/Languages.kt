package dev.pockettts.android.data

import java.util.Locale

/** Understands languages the way people write them: "Polish", "polski", "pl", "pt-PT". */
object Languages {
    private val byName: Map<String, String> by lazy {
        val map = HashMap<String, String>()
        for (code in Locale.getISOLanguages()) {
            val l = Locale(code)
            for (name in listOf(code, runCatching { l.isO3Language }.getOrDefault(""), l.getDisplayLanguage(Locale.ENGLISH), l.getDisplayLanguage(l)))
                if (name.isNotBlank()) map.putIfAbsent(name.lowercase(), code)
        }
        map
    }

    /** [regionOf] gives the usual country of a language code, which Android wants to know. */
    fun parse(text: String, regionOf: (String) -> String): Locale? {
        val t = text.trim()
        val region = Regex("[-_]([A-Za-z]{2})$").find(t)
        val name = (if (region != null) t.substring(0, region.range.first) else t).lowercase()
        val code = byName[name] ?: byName[name.lowercase(Locale.getDefault())]
            ?: Locale.getISOLanguages().firstOrNull { Locale(it).displayLanguage.equals(name, ignoreCase = true) } ?: return null
        return Locale(code, region?.groupValues?.get(1)?.uppercase() ?: regionOf(code))
    }

    /** Several, separated by commas. Null if one of them is not known. */
    fun parseList(text: String, regionOf: (String) -> String): List<Locale>? =
        text.split(',', ';').filter { it.isNotBlank() }.map { parse(it, regionOf) ?: return null }.distinctBy { it.language }.ifEmpty { null }

    /** The language a model's name starts with, as in "czech-vvolhejn" or "english_2026-10". */
    fun guess(vararg names: String): String? = names.firstNotNullOfOrNull { n ->
        val first = n.lowercase().split(Regex("[^\\p{L}\\p{M}]+")).firstOrNull { it.isNotEmpty() }
        first?.let { byName[it] }?.let { Locale(it).getDisplayLanguage(Locale.ENGLISH) }
    }
}
