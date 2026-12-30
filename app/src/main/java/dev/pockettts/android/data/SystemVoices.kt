package dev.pockettts.android.data

import java.util.Locale

/**
 * The voices as Android lists them. An Android voice has no label, only a name, and apps show
 * that name to the user. So it is made to be read: "Alba, English" or "Dad, German 24 layers".
 * The model is part of it because names must be unique across all installed models.
 */
class SystemVoices(
    private val models: ModelStore,
    private val voices: VoiceStore,
    /** The model the user chose for a language, if any. */
    private val choice: (String) -> String? = { null },
) {
    class Entry(val spec: BundleSpec, val locale: Locale, val voiceId: String, val name: String)

    private class Snapshot(val key: Any, val entries: List<Entry>) {
        val byName = entries.associateBy { it.name }
    }

    @Volatile private var cached: Snapshot? = null

    /** Looked up for every utterance, so the list is only rebuilt when voices or models change. */
    private fun snapshot(): Snapshot {
        val installed = models.installed()
        val key = voices.revision.value to installed.map { it.id }
        cached?.takeIf { it.key == key }?.let { return it }
        return Snapshot(key, installed.flatMap { spec ->
            val of = voices.voicesFor(spec.id)
            spec.locales.flatMap { l -> of.map { Entry(spec, l, it.id, "${it.name}, ${label(spec, l)}") } }
        }).also { cached = it }
    }

    fun list(): List<Entry> = snapshot().entries

    /** [language] matters for models that speak several; without it, their main one is meant. */
    fun nameOf(bundle: String, voiceId: String, language: String? = null): String? {
        val of = snapshot().entries.filter { it.spec.id == bundle && it.voiceId == voiceId }
        return (of.firstOrNull { it.locale.language == language } ?: of.firstOrNull())?.name
    }

    /**
     * The usable voice called [name]; also understands the names used before 0.2, which apps may have
     * saved. If its model is gone, the same voice of another model of that language takes over.
     */
    fun find(name: String?): Entry? {
        if (name == null) return null
        val s = snapshot()
        return s.byName[name] ?: s.entries.firstOrNull { oldName(it) == name } ?: standIn(name, s)
    }

    private fun standIn(name: String, s: Snapshot): Entry? {
        for (gone in Catalog.bundles) for (l in gone.locales) {
            val same = s.entries.filter { it.spec.id != gone.id && it.locale.language == l.language }
            val matches = same.filter { name == "${it.name.removeSuffix(", ${label(it.spec, l)}")}, ${label(gone, l)}" || name == oldName(gone, it.voiceId) }
            if (matches.isEmpty()) continue
            val model = Catalog.preferred(matches.map { it.spec }, choice(l.language), l.language)
            return matches.first { it.spec == model }
        }
        return null
    }

    private fun oldName(e: Entry) = oldName(e.spec, e.voiceId)
    private fun oldName(spec: BundleSpec, voiceId: String) = "pocket-${spec.id}-${voiceId.replaceFirst(':', '-')}"

    companion object {
        /** What the app calls a model. */
        fun modelLabel(spec: BundleSpec): String = if (spec.alsoSpeaks.isEmpty()) label(spec, spec.locale) else spec.title

        /** Always in English, so a saved voice stays valid when the phone's language changes. */
        private fun label(spec: BundleSpec, locale: Locale): String =
            locale.getDisplayLanguage(Locale.ENGLISH) + when {
                spec.edition.isNotEmpty() -> " ${spec.edition}"
                spec.layers != 6 -> " ${spec.layers} layers"
                else -> ""
            }

        /** [name], or "[name] 2", "[name] 3"... if it is taken. Case is ignored: names are mostly heard. */
        fun unique(name: String, taken: Collection<String>): String {
            val used = taken.mapTo(HashSet()) { it.lowercase() }
            return (sequenceOf(name) + generateSequence(2) { it + 1 }.map { "$name $it" }).first { it.lowercase() !in used }
        }
    }
}
