package dev.pockettts.android.data

import android.content.Context
import android.os.UserManager
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * Where the app keeps its files. After a reboot Android leaves an app's normal ("private")
 * storage encrypted until the user first unlocks the phone, yet a screen reader has to speak on
 * that very first lock screen. So everything speech needs lives in the "boot" storage
 * (device-protected, readable as soon as Android starts): models, built-in voices and settings.
 * Recordings of custom voices stay in private storage.
 *
 * Paths are relative, e.g. `models/hindi`. Installs from before 0.2 have everything in private
 * storage; [copyToBoot] and [dropCopied] move it over without interrupting speech.
 */
class AppStorage(
    private val bootRoot: File,
    privateRoot: () -> File,
    private val unlockedCheck: () -> Boolean,
) {
    constructor(context: Context) : this(
        context.createDeviceProtectedStorageContext().filesDir,
        { context.filesDir },
        { context.getSystemService(UserManager::class.java).isUserUnlocked },
    )

    private val privateRoot by lazy(privateRoot)
    @Volatile private var unlocked = false
    private val lock = Any()

    /** Whether private storage is readable. Once true it stays true for the life of the process. */
    val isUnlocked: Boolean get() = unlocked || unlockedCheck().also { if (it) unlocked = true }

    fun boot(path: String) = File(bootRoot, path)

    /** A file in private storage. Only meaningful while [isUnlocked]. */
    fun private(path: String) = File(privateRoot, path)

    /** The existing copy of [path], preferring boot storage; new files belong in boot storage. */
    fun locate(path: String): File {
        val b = boot(path)
        if (b.exists() || !isUnlocked) return b
        return private(path).takeIf { it.exists() } ?: b
    }

    /** Deletes every copy of [path]. */
    fun delete(path: String) = synchronized(lock) {
        boot(path).deleteRecursively()
        if (isUnlocked) private(path).deleteRecursively()
    }

    /**
     * Copies [path] from private to boot storage. The copy appears under its final name only when
     * it is complete and on disk. The original stays, because a loaded model may still read it;
     * [dropCopied] removes it the next time the app starts.
     */
    fun copyToBoot(path: String): Boolean {
        val src = private(path)
        val dst = boot(path)
        if (!src.exists() || dst.exists()) return false
        val size = src.walkTopDown().filter { it.isFile }.sumOf { it.length() }
        bootRoot.mkdirs()
        if (bootRoot.usableSpace < size + SPACE_MARGIN) return false
        val tmp = boot("$TMP/${path.replace('/', '_')}")
        tmp.deleteRecursively()
        try {
            src.walkTopDown().forEach { f ->
                val to = if (f == src) tmp else File(tmp, f.relativeTo(src).path)
                if (f.isDirectory) to.mkdirs() else copySynced(f, to)
            }
            return synchronized(lock) {
                // Deleted or replaced by the user while it was being copied.
                if (!src.exists() || dst.exists()) return false
                dst.parentFile?.mkdirs()
                tmp.renameTo(dst)
            }
        } finally {
            tmp.deleteRecursively()
        }
    }

    /** Removes the private original of [path] if boot storage holds a full copy of it. */
    fun dropCopied(path: String): Boolean = synchronized(lock) {
        val src = private(path)
        val dst = boot(path)
        if (!src.exists() || !dst.exists()) return false
        val same = src.walkTopDown().filter { it.isFile }.all { f ->
            val copy = if (f == src) dst else File(dst, f.relativeTo(src).path)
            copy.length() == f.length()
        }
        same && src.deleteRecursively()
    }

    /**
     * Puts the complete boot folder [from] in the place of every copy of [path]. Whatever moment the
     * app is stopped at, calling it again with the same arguments finishes the job.
     */
    fun replace(path: String, from: String) = synchronized(lock) {
        val dst = boot(path)
        val old = boot("$from.old")
        if (!boot(from).exists()) throw IOException("$from is gone")
        old.deleteRecursively()
        if (dst.exists() && !dst.renameTo(old)) throw IOException("Could not replace $path")
        dst.parentFile?.mkdirs()
        if (!boot(from).renameTo(dst)) {
            old.renameTo(dst)
            throw IOException("Could not replace $path")
        }
        old.deleteRecursively()
        if (isUnlocked) private(path).deleteRecursively()
    }

    /** Writes [src] to the boot file [path] in one step, so a reader never sees half of it. */
    fun mirrorToBoot(src: File, path: String) = src.inputStream().use { writeToBoot(it, path) }

    fun writeToBoot(content: InputStream, path: String) {
        val dst = boot(path)
        val tmp = File(dst.path + ".tmp")
        try {
            writeSynced(content, tmp)
            Files.move(tmp.toPath(), dst.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } finally {
            tmp.delete()
        }
    }

    private fun copySynced(src: File, dst: File) = src.inputStream().use { writeSynced(it, dst) }

    private fun writeSynced(content: InputStream, dst: File) {
        dst.parentFile?.mkdirs()
        FileOutputStream(dst).use { o -> content.copyTo(o, 1 shl 20); o.fd.sync() }
    }

    companion object {
        private const val TMP = ".moving"
        private const val SPACE_MARGIN = 50L * 1024 * 1024
    }
}
