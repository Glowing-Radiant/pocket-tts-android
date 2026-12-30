package dev.pockettts.android.data

import dev.pockettts.core.VoicePrompt
import dev.pockettts.core.Wav
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/**
 * The `.pocketvoice` file: one or more custom voices, to back up or pass on. It is a zip with
 * `voices.json` (names and origin) and, per voice, `<id>/reference.wav`. Every model computes its
 * voice print from that recording again. Blended voices are the exception: theirs is mixed from
 * two voices, so the file carries it as `<id>/emb_<model>.safetensors`.
 *
 * Files come from outside the app, so [read] takes only the entries it knows, by exact name, and
 * limits their size and number.
 */
object VoiceFile {
    const val EXTENSION = "pocketvoice"
    /** What Android calls a file type it does not know. A private type would be dropped in transit. */
    const val MIME = "application/octet-stream"

    class Item(val meta: VoiceStore.CustomMeta, val reference: File, val embeddings: List<File>)

    /** [message] is meant for the user. */
    class InvalidFile(message: String, cause: Throwable? = null) : IOException(message, cause)

    @Serializable
    private data class Manifest(val format: String = "", val version: Int = 0, val voices: List<VoiceStore.CustomMeta> = emptyList())

    private const val FORMAT = "pocket-tts-voices"
    private const val VERSION = 1
    private const val MANIFEST = "voices.json"
    private const val MAX_VOICES = 500
    private const val MAX_MANIFEST = 1L shl 20
    private const val MAX_REFERENCE = 10L shl 20
    private const val MAX_EMBEDDING = 4L shl 20
    private val ID = Regex("[0-9a-f]{8}")
    private val ENTRY = Regex("([0-9a-f]{8})/(reference\\.wav|emb_[A-Za-z0-9_-]{1,60}\\.safetensors)")
    private val json = Json { ignoreUnknownKeys = true; prettyPrint = true; encodeDefaults = true }

    fun write(out: OutputStream, items: List<Item>) {
        ZipOutputStream(out).use { zip ->
            zip.putNextEntry(ZipEntry(MANIFEST))
            zip.write(json.encodeToString(Manifest.serializer(), Manifest(FORMAT, VERSION, items.map { it.meta })).toByteArray())
            zip.closeEntry()
            for (item in items) for (f in listOf(item.reference) + item.embeddings) {
                zip.putNextEntry(ZipEntry("${item.meta.id}/${f.name}"))
                f.inputStream().use { it.copyTo(zip) }
                zip.closeEntry()
            }
        }
    }

    /** Unpacks a voice file into the empty folder [dir] and checks every voice in it. */
    fun read(input: InputStream, dir: File): List<Item> {
        val manifest = unpack(input, dir)
        if (manifest.version > VERSION) throw InvalidFile("This voice file was made by a newer version of Pocket TTS. Update the app to open it.")
        val voices = manifest.voices.distinctBy { it.id }
        if (voices.isEmpty()) throw InvalidFile("This file has no voices in it.")
        return voices.map { meta ->
            val folder = File(dir, meta.id)
            val reference = File(folder, "reference.wav")
            val ok = ID.matches(meta.id) && reference.exists() &&
                runCatching { Wav.read(reference).let { it.sampleRate == 24000 && it.durationSec in 0.5..60.0 } }.getOrDefault(false)
            if (!ok) throw damaged()
            Item(meta, reference, folder.listFiles().orEmpty().filter { it.name.startsWith("emb_") && isUsable(it) })
        }
    }

    private fun unpack(input: InputStream, dir: File): Manifest {
        var manifest: Manifest? = null
        var entries = 0
        try {
            ZipInputStream(input).use { zip ->
                while (true) {
                    val name = (zip.nextEntry ?: break).name
                    if (++entries > MAX_VOICES * 4) throw damaged()
                    if (name == MANIFEST) {
                        val f = File(dir, MANIFEST)
                        copy(zip, f, MAX_MANIFEST)
                        manifest = json.decodeFromString(Manifest.serializer(), f.readText()).takeIf { it.format == FORMAT }
                    } else if (ENTRY.matches(name)) {
                        copy(zip, File(dir, name), if (name.endsWith(".wav")) MAX_REFERENCE else MAX_EMBEDDING)
                    }
                }
            }
        } catch (e: InvalidFile) {
            throw e
        } catch (e: Exception) { // broken zip, cut-off download, broken JSON
            throw if (entries == 0) notAVoiceFile(e) else damaged(e)
        }
        return manifest ?: throw notAVoiceFile()
    }

    private fun copy(from: InputStream, to: File, limit: Long) {
        to.parentFile?.mkdirs()
        FileOutputStream(to).use { out ->
            val buf = ByteArray(64 * 1024)
            var total = 0L
            while (true) {
                val n = from.read(buf)
                if (n < 0) break
                total += n
                if (total > limit) throw damaged()
                out.write(buf, 0, n)
            }
        }
    }

    private fun isUsable(embedding: File) = runCatching {
        VoicePrompt.Embedding.load(embedding).let { e -> (e.dim == 1024 || e.dim == 512) && e.frames in 1..1000 && e.data.all { it.isFinite() } }
    }.getOrDefault(false)

    private fun notAVoiceFile(cause: Throwable? = null) = InvalidFile("This is not a Pocket TTS voice file.", cause)
    private fun damaged(cause: Throwable? = null) = InvalidFile("This voice file is damaged or incomplete.", cause)
}
