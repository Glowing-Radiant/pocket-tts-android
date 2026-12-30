package dev.pockettts.android.data

import dev.pockettts.core.BundleConfig
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.util.zip.ZipInputStream

/**
 * A model brought by the user: a zip of one ONNX export, as the pocket-tts exporters write it
 * (`bundle.json`, tokenizer, `flow_lm_main*.onnx` and so on), either at the top or in a folder.
 * `voices/` may hold voices, and `pocketmodel.json` may say what to call the model ([Info]).
 *
 * Files come from outside the app, so [read] takes only the entries it knows, chooses itself where
 * they go, and limits their size and number.
 */
object ModelFile {
    /** Optional. Everything in it can be changed by the user while importing. */
    @Serializable
    data class Info(
        val name: String = "",
        /** Language codes, the main one first, e.g. "cs" or "pt-PT". */
        val languages: List<String> = emptyList(),
        val credit: String = "",
        val sampleText: String = "",
    )

    class Contents(val dir: File, val config: BundleConfig, val info: Info, val voices: List<File>) {
        /** The model's own files, by name. */
        val files: List<String> get() = dir.listFiles().orEmpty().filter { it.isFile }.map { it.name }.sorted()
    }

    /** [message] is meant for the user. */
    class InvalidFile(message: String, cause: Throwable? = null) : IOException(message, cause)

    const val INFO = "pocketmodel.json"
    private const val VOICES = "voices"
    private const val MB = 1L shl 20
    private const val MAX_ENTRIES = 5000
    private const val MAX_VOICES = 200
    private const val SPACE_MARGIN = 100 * MB
    private val PARTS = listOf("text_conditioner", "flow_lm_main", "flow_lm_flow", "mimi_decoder")
    private val GRAPH = Regex("(${PARTS.joinToString("|")}|mimi_encoder)(_int8|_int4)?\\.onnx([._]data)?")
    private val SMALL = Regex("bundle\\.json|${Regex.escape(INFO)}|${Regex.escape(BundleConfig.OVERRIDES_FILE)}")
    private val TABLE = Regex("[A-Za-z0-9_-][A-Za-z0-9_.-]{0,80}\\.(model|npy)")
    private val VOICE = Regex("[\\p{L}\\p{N}][\\p{L}\\p{M}\\p{N} _.()-]{0,80}\\.(wav|mp3|flac|ogg|m4a|safetensors|bin)", RegexOption.IGNORE_CASE)
    private val json = Json { ignoreUnknownKeys = true; coerceInputValues = true }

    /** Whether the zip in [input] holds a model rather than voices; null if it cannot be told. */
    fun looksLikeModel(input: InputStream): Boolean? = runCatching {
        ZipInputStream(input).use { zip ->
            generateSequence { zip.nextEntry }.take(MAX_ENTRIES).firstNotNullOfOrNull { e ->
                val name = e.name.replace('\\', '/').substringAfterLast('/')
                when {
                    e.name == "voices.json" -> false
                    name == "bundle.json" || name == INFO || GRAPH.matches(name) -> true
                    else -> null
                }
            }
        }
    }.getOrNull()

    /** Unpacks a model into the empty folder [dir] and checks that it is complete. */
    fun read(input: InputStream, dir: File, freeSpace: () -> Long = { dir.usableSpace }): Contents {
        val root = unpack(input, dir, freeSpace)
        val config = try {
            BundleConfig.load(File(root, "bundle.json"))
        } catch (e: IllegalStateException) { // says what is not supported
            throw InvalidFile(e.message ?: "This model cannot be used.", e)
        } catch (e: Exception) {
            throw damaged(e)
        }
        val names = root.list().orEmpty().toSet()
        val missing = PARTS.filter { p -> names.none { it.startsWith(p) && it.endsWith(".onnx") } } +
            listOfNotNull(config.tokenizerFile, config.bosBeforeVoiceFile?.takeIf { config.insertBosBeforeVoice }).filter { it !in names }
        if (missing.isNotEmpty()) throw InvalidFile("This model is incomplete. Missing: ${missing.joinToString()}.")
        val info = File(root, INFO).takeIf { it.exists() }?.let { f ->
            runCatching { json.decodeFromString(Info.serializer(), f.readText()) }.getOrElse { throw InvalidFile("The $INFO in this file has a mistake in it.", it) }
        } ?: Info()
        return Contents(root, config, info, File(root, VOICES).listFiles().orEmpty().sortedBy { it.name.lowercase() })
    }

    /** Returns the folder that has the model in it. */
    private fun unpack(input: InputStream, dir: File, freeSpace: () -> Long): File {
        val folders = LinkedHashMap<String, File>() // by their path in the zip
        var root: File? = null
        var entries = 0
        var voices = 0
        var unconverted = false
        try {
            ZipInputStream(input).use { zip ->
                while (true) {
                    val entry = zip.nextEntry ?: break
                    if (++entries > MAX_ENTRIES) throw damaged()
                    val path = entry.name.replace('\\', '/').split('/').filter { it.isNotEmpty() }
                    if (entry.isDirectory || path.isEmpty() || path.any { it.startsWith(".") || it == "__MACOSX" }) continue
                    val name = path.last()
                    val isVoice = path.size > 1 && path[path.size - 2] == VOICES
                    val limit = when {
                        isVoice -> if (VOICE.matches(name) && ++voices <= MAX_VOICES) 64 * MB else continue
                        GRAPH.matches(name) -> 2048 * MB
                        SMALL.matches(name) -> 4 * MB
                        TABLE.matches(name) -> 64 * MB
                        else -> { if (name.endsWith(".safetensors")) unconverted = true; continue }
                    }
                    val folder = folders.getOrPut(path.dropLast(if (isVoice) 2 else 1).joinToString("/")) { File(dir, "${folders.size}") }
                    if (name == "bundle.json") {
                        if (root != null) throw InvalidFile("There is more than one model in this file. Import them one at a time.")
                        root = folder
                    }
                    copy(zip, File(if (isVoice) File(folder, VOICES) else folder, name), limit, freeSpace)
                }
            }
        } catch (e: InvalidFile) {
            throw e
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) { // broken zip, cut-off download
            throw if (entries == 0) notAModel(e) else damaged(e)
        }
        val found = root ?: throw if (unconverted)
            InvalidFile("This model has not been converted for phones. Pocket TTS needs an ONNX export of it, with a bundle.json.") else notAModel()
        folders.values.filter { it != found }.forEach { it.deleteRecursively() }
        return found
    }

    private fun copy(from: InputStream, to: File, limit: Long, freeSpace: () -> Long) {
        to.parentFile?.mkdirs()
        FileOutputStream(to).use { out ->
            val buf = ByteArray(1 shl 20)
            var total = 0L
            var room = freeSpace() - SPACE_MARGIN
            while (true) {
                val n = from.read(buf)
                if (n < 0) break
                total += n
                room -= n
                if (total > limit) throw damaged()
                if (room < 0) throw InvalidFile("There is not enough free space on this phone for this model.")
                out.write(buf, 0, n)
            }
            out.fd.sync()
        }
    }

    private fun notAModel(cause: Throwable? = null) = InvalidFile("This is not a Pocket TTS model. It has to be a zip file with a bundle.json and ONNX files in it.", cause)
    private fun damaged(cause: Throwable? = null) = InvalidFile("This model file is damaged or incomplete.", cause)
}
