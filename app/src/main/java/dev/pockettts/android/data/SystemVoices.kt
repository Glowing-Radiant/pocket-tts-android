package dev.pockettts.android.data

import java.util.Locale

/**
 * The voices as Android lists them. An Android voice has no label, only a name, and apps show
 * that name to the user. So it is made to be read: "Alba, English" or "Dad, German 24 layers".
 * The model is part of it because names must be unique across all installed models.
 */
class SystemVoices(private val models: ModelStore, private val voices: VoiceStore) {
    class Entry(val spec: BundleSpec, val voiceId: String, val name: String)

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
            voices.voicesFor(spec.id).map { Entry(spec, it.id, "${it.name}, ${modelLabel(spec)}") }
        }).also { cached = it }
    }

    fun list(): List<Entry> = snapshot().entries

    fun nameOf(bundle: String, voiceId: String): String? =
        snapshot().entries.firstOrNull { it.spec.id == bundle && it.voiceId == voiceId }?.name

    /** The usable voice called [name]; also understands the names used before 0.2, which apps may have saved. */
    fun find(name: String?): Entry? {
        if (name == null) return null
        val s = snapshot()
        return s.byName[name] ?: s.entries.firstOrNull { oldName(it) == name }
    }

    private fun oldName(e: Entry) = "pocket-${e.spec.id}-${e.voiceId.replaceFirst(':', '-')}"

    companion object {
        /** Always in English, so a saved voice stays valid when the phone's language changes. */
        fun modelLabel(spec: BundleSpec): String =
            spec.locale.getDisplayLanguage(Locale.ENGLISH) + if (spec.layers == 6) "" else " ${spec.layers} layers"

        /** [name], or "[name] 2", "[name] 3"... if it is taken. Case is ignored: names are mostly heard. */
        fun unique(name: String, taken: Collection<String>): String {
            val used = taken.mapTo(HashSet()) { it.lowercase() }
            return (sequenceOf(name) + generateSequence(2) { it + 1 }.map { "$name $it" }).first { it.lowercase() !in used }
        }
    }
}
