package dev.pockettts.android.ui

import android.app.Application
import android.content.Intent
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.FileProvider
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import dev.pockettts.android.PocketApp
import dev.pockettts.android.audio.PcmPlayer
import dev.pockettts.android.data.Catalog
import dev.pockettts.android.data.SpeakText
import dev.pockettts.core.Audio
import dev.pockettts.core.AudioOps
import dev.pockettts.core.PocketTtsEngine
import dev.pockettts.core.SpeechRateProcessor
import dev.pockettts.core.SynthesisParams
import dev.pockettts.core.SynthesisStats
import dev.pockettts.core.Wav
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** What the sliders and switches of the Speak tab are set to. */
data class SpeakSettings(
    val speed: Float = 1f,
    val pitch: Float = 1f,
    val temperature: Float = 0.3f,
    val lsdSteps: Int = 1,
    /** -1 = automatic */
    val framesAfterEos: Int = -1,
    val firstChunkFrames: Int = 2,
    val fixedSeed: Boolean = false,
    val seed: Long = 42,
) {
    fun params() = SynthesisParams(
        temperature = temperature,
        lsdSteps = lsdSteps,
        framesAfterEos = framesAfterEos.takeIf { it >= 0 },
        seed = if (fixedSeed) seed else null,
        firstChunkFrames = firstChunkFrames,
        playbackRate = speed,
    )
}

/** Finished speech, kept until the next one so it can be heard again, saved and shared. */
class SpeakResult(val text: String, val audio: Audio, val stats: SynthesisStats, val chunks: List<String>) {
    val seconds: Double get() = audio.samples.size.toDouble() / audio.sampleRate
}

enum class SpeakPhase(val label: String) {
    IDLE(""), LOADING("Loading the model…"), PREPARING("Preparing the voice…"), SPEAKING("Speaking…"),
}

data class SpeakUi(
    val settings: SpeakSettings = SpeakSettings(),
    val phase: SpeakPhase = SpeakPhase.IDLE,
    val result: SpeakResult? = null,
    val error: String? = null,
) {
    val busy: Boolean get() = phase != SpeakPhase.IDLE
}

class SpeakViewModel(app: Application, private val saved: SavedStateHandle) : AndroidViewModel(app) {
    private val pocket = app as PocketApp
    val ui = MutableStateFlow(SpeakUi())
    /** Compose state, not part of [ui]: a text field fed through a flow lags behind fast typing. */
    var text by mutableStateOf(saved[TEXT] ?: "")
        private set
    private var token: PocketTtsEngine.CancelToken? = null

    fun write(new: String) {
        text = new
        // Survives Android closing the app in the background; that storage only takes so much.
        saved[TEXT] = new.take(20_000)
    }

    fun set(f: (SpeakSettings) -> SpeakSettings) = ui.update { it.copy(settings = f(it.settings)) }

    fun fail(message: String) = ui.update { it.copy(error = message) }

    fun speak(bundle: String, voiceId: String) {
        val s = ui.value.settings
        val text = this.text.ifBlank { Catalog.sampleText(bundle) }
        job(SpeakPhase.LOADING) { t ->
            ui.update { it.copy(result = null) }
            val chunks = pocket.engines.engine(bundle).planChunks(text, s.params()).map { it.text }
            show(t, SpeakPhase.PREPARING)
            pocket.engines.voice(bundle, voiceId)
            if (t.isCancelled) return@job
            show(t, SpeakPhase.SPEAKING)
            val out = ArrayList<FloatArray>()
            val player = PcmPlayer(RATE)
            try {
                val proc = SpeechRateProcessor(RATE).apply { speed = s.speed; pitch = s.pitch }
                fun play(pcm: FloatArray) {
                    out.add(pcm)
                    // In short pieces, so Stop is heard at once.
                    var i = 0
                    while (i < pcm.size && !t.isCancelled) {
                        val end = minOf(i + RATE / 10, pcm.size)
                        player.write(pcm.copyOfRange(i, end)); i = end
                    }
                }
                val stats = pocket.engines.synthesize(bundle, voiceId, text, s.params(), t) { play(proc.process(it)) }
                if (t.isCancelled) return@job
                play(proc.flush())
                val result = SpeakResult(text, Audio(AudioOps.concat(out), RATE), stats, chunks)
                if (token === t) ui.update { it.copy(result = result) }
                player.drain { t.isCancelled }
            } finally {
                player.stop()
            }
        }
    }

    /** Plays the last result once more, without generating it again. */
    fun replay() {
        val audio = ui.value.result?.audio ?: return
        job(SpeakPhase.SPEAKING) { t -> PcmPlayer.playBlocking(audio) { t.isCancelled } }
    }

    fun stop() {
        token?.cancel()
        token = null
        ui.update { it.copy(phase = SpeakPhase.IDLE) }
    }

    private fun job(first: SpeakPhase, block: (PocketTtsEngine.CancelToken) -> Unit) {
        stop()
        val t = pocket.engines.newJob()
        token = t
        ui.update { it.copy(phase = first, error = null) }
        viewModelScope.launch(Dispatchers.Default) {
            try {
                block(t)
            } catch (e: Throwable) {
                if (token === t && !t.isCancelled) fail("Could not speak: ${e.message ?: e}")
            } finally {
                if (token === t) ui.update { it.copy(phase = SpeakPhase.IDLE) }
            }
        }
    }

    private fun show(t: PocketTtsEngine.CancelToken, phase: SpeakPhase) { if (token === t && !t.isCancelled) ui.update { it.copy(phase = phase) } }

    /** Writes [result] as a WAV file to the place the user picked. */
    suspend fun save(result: SpeakResult, to: Uri) = withContext(Dispatchers.IO) {
        val f = File.createTempFile("save", ".wav", pocket.cacheDir)
        try {
            Wav.write(f, result.audio)
            (pocket.contentResolver.openOutputStream(to, "wt") ?: error("the file cannot be written")).use { o -> f.inputStream().use { it.copyTo(o) } }
        } finally {
            f.delete()
        }
    }

    /** Writes [result] to a WAV file in the cache and returns a share intent for it. */
    suspend fun shareIntent(result: SpeakResult): Intent = withContext(Dispatchers.IO) {
        val dir = File(pocket.cacheDir, "exports").apply { mkdirs() }
        // Earlier ones, once the app they were shared with has surely read them.
        dir.listFiles()?.filter { it.lastModified() < System.currentTimeMillis() - 24 * 3600_000L }?.forEach { it.delete() }
        val f = File(dir, "${SpeakText.audioName(result.text)}.wav")
        Wav.write(f, result.audio)
        val uri = FileProvider.getUriForFile(pocket, "${pocket.packageName}.files", f)
        Intent(Intent.ACTION_SEND).setType("audio/wav").putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }

    override fun onCleared() { stop() }

    private companion object { const val TEXT = "text"; const val RATE = 24000 }
}
