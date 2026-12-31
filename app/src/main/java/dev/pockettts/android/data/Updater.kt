package dev.pockettts.android.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File
import java.io.IOException
import java.security.MessageDigest

/**
 * Looks for new versions of the app on GitHub and downloads them. Installing is up to Android, which
 * asks the user and accepts only an APK signed with the same key as the installed one.
 */
class Updater(
    /** Version of the installed app. */
    val installed: String,
    private val scope: CoroutineScope,
    private val releasesUrl: String = RELEASES,
    /** Folder for downloads; only used once the app is open, so it may be in private storage. */
    folder: () -> File,
) {
    enum class Phase { IDLE, CHECKING, UP_TO_DATE, AVAILABLE, DOWNLOADING, READY }

    data class State(
        val phase: Phase = Phase.IDLE,
        val update: AppUpdate? = null,
        val downloaded: Long = 0,
        val error: String? = null,
        /** The verified APK, once [phase] is [Phase.READY]. */
        val apk: File? = null,
    )

    private val dir by lazy(folder)
    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state
    private var job: Job? = null

    /** Asks GitHub for a newer version. A [quiet] check, which nobody asked for, does not report failures. */
    @Synchronized
    fun check(quiet: Boolean = false): Job? {
        if (job?.isActive == true || isReady()) return null
        _state.value = State(Phase.CHECKING)
        return start {
            _state.value = try {
                val found = AppUpdate.newerThan(installed, Downloader.fetchText(releasesUrl))
                // Whatever else is there was installed or replaced since.
                dir.listFiles().orEmpty().filter { found == null || !it.name.startsWith(apkFile(found).name) }.forEach { it.delete() }
                if (found == null) State(Phase.UP_TO_DATE) else State(Phase.AVAILABLE, found)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                State(error = if (quiet) null else "Could not check for updates. ${reason(e)}")
            }
        }
    }

    /** Downloads the update that was found and checks that it arrived intact. */
    @Synchronized
    fun download(): Job? {
        val update = _state.value.update ?: return null
        if (job?.isActive == true || isReady()) return null
        _state.value = State(Phase.DOWNLOADING, update)
        return start {
            _state.value = try {
                val apk = apkFile(update)
                Downloader.download(update.apkUrl, apk) { n -> _state.update { it.copy(downloaded = it.downloaded + n) } }
                if (apk.length() != update.apkBytes || (update.sha256 != null && !sha256(apk).equals(update.sha256, ignoreCase = true))) {
                    apk.delete()
                    throw IOException("The file arrived damaged.")
                }
                State(Phase.READY, update, update.apkBytes, apk = apk)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                State(Phase.AVAILABLE, update, error = "Could not download the update. ${reason(e)}")
            }
        }
    }

    /** Stops the download. What has arrived is kept, and the next try carries on from there. */
    @Synchronized
    fun cancelDownload() {
        if (_state.value.phase != Phase.DOWNLOADING) return
        job?.cancel()
        _state.update { State(Phase.AVAILABLE, it.update) }
    }

    /** Android may clear the cache, and the APK with it, at any time. */
    private fun isReady() = _state.value.apk?.exists() == true

    /** Waits for a download that was stopped, which may still be writing to the same file. */
    private fun start(work: suspend () -> Unit): Job {
        val before = job
        return scope.launch(Dispatchers.IO) { before?.join(); work() }.also { job = it }
    }

    private fun apkFile(u: AppUpdate) = File(dir, "pocket-tts-${u.version.replace(Regex("[^A-Za-z0-9.-]"), "_")}.apk")

    private fun reason(e: Exception) = when (e) {
        is java.net.UnknownHostException, is java.net.ConnectException, is java.net.SocketTimeoutException -> "Is the phone online?"
        is kotlinx.serialization.SerializationException -> "GitHub sent something unexpected."
        else -> e.message.orEmpty().let { if (Regex("HTTP (403|429)\\b") in it) "GitHub is limiting requests from this network. Try again in an hour." else it }
    }

    private fun sha256(f: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        f.inputStream().use { input ->
            val buf = ByteArray(256 * 1024)
            while (true) { val n = input.read(buf); if (n < 0) break; md.update(buf, 0, n) }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    private companion object {
        const val RELEASES = "https://api.github.com/repos/Glowing-Radiant/pocket-tts-android/releases?per_page=30"
    }
}
