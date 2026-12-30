package dev.pockettts.android.data

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.util.Locale

/** A model the user added from a file, as remembered in its folder. */
@Serializable
data class ImportedModel(
    val id: String,
    val title: String,
    val edition: String,
    /** Language tags, the main one first. */
    val languages: List<String>,
    val layers: Int,
    val megabytes: Int,
    val credit: String,
    val sampleText: String,
    val files: List<String>,
    val voices: List<Voice>,
) {
    @Serializable
    data class Voice(val key: String, val label: String, val file: String)

    fun toSpec(): BundleSpec {
        val locales = languages.map { Locale.forLanguageTag(it) }
        // A model that brings no voices starts with recordings from Kyutai's library.
        val own = voices.map { BuiltinVoice(it.key, it.label, "from the model file", kind = if (".clip." in it.file) BuiltinVoice.Kind.CLIP else BuiltinVoice.Kind.REPO_STATE) }
        return BundleSpec(
            id, title, locales.first(), layers, megabytes,
            "Imported from a file. ${locales.joinToString { it.getDisplayLanguage(Locale.ENGLISH) }}.",
            HfSource("", ""), files, credit, own.ifEmpty { Catalog.starterClips }, own.firstOrNull()?.key ?: Catalog.starterClips.first().key,
            edition = edition, alsoSpeaks = locales.drop(1), imported = true, sampleText = sampleText.ifBlank { null },
        )
    }

    fun save(dir: File) = File(dir, FILE).writeText(json.encodeToString(serializer(), this))

    companion object {
        const val PREFIX = "import_"
        const val FILE = "imported.json"
        private val json = Json { ignoreUnknownKeys = true; prettyPrint = true }

        fun load(dir: File): ImportedModel? = runCatching { json.decodeFromString(serializer(), File(dir, FILE).readText()) }
            .getOrNull()?.takeIf { it.id == dir.name && it.languages.isNotEmpty() }
    }
}
