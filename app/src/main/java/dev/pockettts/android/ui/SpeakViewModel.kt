package dev.pockettts.android.ui

import android.app.Application
import android.content.Intent
import androidx.core.content.FileProvider
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import dev.pockettts.android.PocketApp
import dev.pockettts.android.audio.PcmPlayer
import dev.pockettts.android.data.Catalog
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
import java.io.File

data class SpeakUi(
    val text: String = "",
    val temperature: Float = 0.3f,
    val lsdSteps: Int = 1,
    val speed: Float = 1f,
    val pitch: Float = 1f,
    /** -1 = automatic */
    val framesAfterEos: Int = -1,
    val fixedSeed: Boolean = false,
    val seed: Long = 42,
    val firstChunkFrames: Int = 2,
    val busy: Boolean = false,
    val phase: String = "",
    val stats: SynthesisStats? = null,
    val error: String? = null,
    val hasAudio: Boolean = false,
    val chunks: List<String> = emptyList(),
)

class SpeakViewModel(app: Application) : AndroidViewModel(app) {
    private val pocket = app as PocketApp
    val ui = MutableStateFlow(SpeakUi())
    private var token: PocketTtsEngine.CancelToken? = null
    private var player: PcmPlayer? = null
    private var lastAudio: Audio? = null

    fun update(f: (SpeakUi) -> SpeakUi) = ui.update(f)

    fun params(s: SpeakUi = ui.value) = SynthesisParams(
        temperature = s.temperature,
        lsdSteps = s.lsdSteps,
        framesAfterEos = s.framesAfterEos.takeIf { it >= 0 },
        seed = if (s.fixedSeed) s.seed else null,
        firstChunkFrames = s.firstChunkFrames,
        playbackRate = s.speed,
    )

    fun speak(bundle: String, voiceId: String) {
        stop()
        val s = ui.value
        val text = s.text.ifBlank { Catalog.sampleText(bundle) }
        val t = pocket.engines.newJob()
        token = t
        ui.update { it.copy(busy = true, phase = "Loading model…", error = null, stats = null) }
        viewModelScope.launch(Dispatchers.Default) {
            val out = ArrayList<FloatArray>()
            var p: PcmPlayer? = null
            try {
                val eng = pocket.engines.engine(bundle)
                ui.update { it.copy(phase = "Preparing voice…", chunks = eng.planChunks(text, params(s)).map { c -> c.text }) }
                pocket.engines.voice(bundle, voiceId)
                if (t.isCancelled) return@launch
                ui.update { it.copy(phase = "Speaking…") }
                p = PcmPlayer().also { player = it }
                val proc = SpeechRateProcessor(24000).apply { speed = s.speed; pitch = s.pitch }
                val stats = pocket.engines.synthesize(bundle, voiceId, text, params(s), t) { pcm ->
                    val o = proc.process(pcm)
                    out.add(o)
                    p.write(o)
                }
                val tail = proc.flush()
                out.add(tail); p.write(tail)
                lastAudio = Audio(AudioOps.concat(out), 24000)
                ui.update { it.copy(stats = stats, hasAudio = true, phase = "Playing…") }
                p.drain()
            } catch (e: Throwable) {
                ui.update { it.copy(error = e.message ?: e.toString()) }
            } finally {
                p?.stop()
                if (token === t) ui.update { it.copy(busy = false, phase = "") }
            }
        }
    }

    fun stop() {
        token?.cancel()
        player?.stop()
        player = null
        ui.update { it.copy(busy = false, phase = "") }
    }

    /** Writes the last result to a WAV in the cache and returns a share intent for it. */
    fun shareIntent(): Intent? {
        val a = lastAudio ?: return null
        val dir = File(pocket.cacheDir, "exports").apply { mkdirs() }
        val f = File(dir, "pocket-tts-${System.currentTimeMillis()}.wav")
        Wav.write(f, a)
        val uri = FileProvider.getUriForFile(pocket, "${pocket.packageName}.files", f)
        return Intent(Intent.ACTION_SEND).setType("audio/wav").putExtra(Intent.EXTRA_STREAM, uri)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }

    override fun onCleared() { stop() }
}
