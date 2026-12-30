package dev.pockettts.android.data

import java.text.Collator
import java.util.Locale

/** One voice in the Voices tab. A custom voice is one row, whatever number of models it can speak with. */
data class VoiceRow(
    /** Unique in the list; built-in voices of different models share a [voiceId]. */
    val key: String,
    val voiceId: String,
    val name: String,
    /** Installed models this voice can speak with: one for a built-in voice, none if no installed model can clone. */
    val models: List<BundleSpec>,
    /** Made, cloned or imported by the user. */
    val mine: Boolean,
    /** Ready to speak: downloaded, or [mine]. */
    val onPhone: Boolean,
    val recommended: Boolean,
    /** "Female", or how a custom voice was made. */
    val about: String,
    /** Models whose default voice this is. */
    val defaultFor: List<BundleSpec>,
    val createdAt: Long = 0,
)

enum class VoiceFilter(val label: String) { ALL("All"), RECOMMENDED("Recommended"), DOWNLOADED("Downloaded"), MINE("My voices") }

enum class VoiceSort(val label: String) { RECOMMENDED("Recommended first"), NAME("Name"), LANGUAGE("Language"), NEWEST("Newest first") }

data class VoiceSection(val title: String?, val rows: List<VoiceRow>)

object VoiceList {
    /** Reads every voice of the [installed] models. [defaultOf] gives a model's default voice id. Blocking. */
    fun load(installed: List<BundleSpec>, voices: VoiceStore, defaultOf: (String) -> String?): List<VoiceRow> {
        val defaults = installed.associate { it.id to defaultOf(it.id) }
        val cloning = installed.filter { it.canClone }
        val mine = voices.customVoices().map { v ->
            VoiceRow(
                v.id, v.id, v.name, cloning, mine = true, onPhone = true, recommended = false, about = v.subtitle,
                defaultFor = cloning.filter { defaults[it.id] == v.id }, createdAt = v.createdAt,
            )
        }
        val builtin = installed.flatMap { spec ->
            spec.voices.map { v ->
                val id = "b:${v.key}"
                VoiceRow(
                    "${spec.id}/$id", id, v.label, listOf(spec), mine = false, onPhone = voices.hasBuiltin(spec.id, v.key),
                    recommended = Catalog.isRecommended(spec, v), about = v.gender.replaceFirstChar { it.uppercase() },
                    defaultFor = if (defaults[spec.id] == id) listOf(spec) else emptyList(),
                )
            }
        }
        return mine + builtin
    }

    /**
     * The rows to show, in order and under headings. [model] limits the list to one language model.
     * Every word of [query] has to start a word of the voice's name, description or languages.
     */
    fun arrange(rows: List<VoiceRow>, filter: VoiceFilter, model: String?, sort: VoiceSort, query: String = ""): List<VoiceSection> {
        val words = query.lowercase().split(' ').filter { it.isNotBlank() }
        val shown = rows.filter { r ->
            (model == null || r.models.any { it.id == model } || (r.mine && r.models.isEmpty())) &&
                when (filter) {
                    VoiceFilter.ALL -> true
                    VoiceFilter.RECOMMENDED -> r.recommended
                    VoiceFilter.DOWNLOADED -> r.onPhone && !r.mine
                    VoiceFilter.MINE -> r.mine
                } && matches(r, words)
        }
        val collator = Collator.getInstance()
        val byName = Comparator<VoiceRow> { a, b -> collator.compare(a.name, b.name) }
        val newest = compareByDescending<VoiceRow> { it.createdAt }.then(byName)
        val (mine, builtin) = shown.partition { it.mine }
        val sections = when (sort) {
            VoiceSort.NAME -> listOf(VoiceSection(null, shown.sortedWith(byName)))
            VoiceSort.NEWEST -> listOf(
                VoiceSection("My voices", mine.sortedWith(newest)),
                VoiceSection("Built-in voices", builtin.sortedWith(byName)),
            )
            VoiceSort.LANGUAGE -> listOf(VoiceSection("My voices", mine.sortedWith(byName))) +
                builtin.groupBy { it.models.single() }.map { (spec, of) ->
                    VoiceSection(SystemVoices.modelLabel(spec), of.sortedWith(compareByDescending<VoiceRow> { it.onPhone }.then(byName)))
                }.sortedWith { a, b -> collator.compare(a.title, b.title) }
            VoiceSort.RECOMMENDED -> {
                val groups = shown.groupBy { r ->
                    when {
                        r.defaultFor.any { model == null || it.id == model } -> "In use"
                        r.mine -> "My voices"
                        r.recommended -> "Recommended"
                        r.onPhone -> "Downloaded"
                        else -> "More voices"
                    }
                }
                listOf("In use", "My voices", "Recommended", "Downloaded", "More voices").map { title ->
                    VoiceSection(title, groups[title].orEmpty().sortedWith(if (title == "My voices") newest else byName))
                }
            }
        }
        return sections.filter { it.rows.isNotEmpty() }
    }

    private fun matches(r: VoiceRow, words: List<String>): Boolean {
        if (words.isEmpty()) return true
        val text = (listOf(r.name, r.about) + r.models.map { SystemVoices.modelLabel(it) } +
            r.models.flatMap { m -> m.alsoSpeaks.ifEmpty { null }?.let { m.locales }.orEmpty() }.map { it.getDisplayLanguage(Locale.ENGLISH) }).joinToString(" ").lowercase()
            .split(Regex("[\\s(),·]+"))
        return words.all { w -> text.any { it.startsWith(w) } }
    }
}
