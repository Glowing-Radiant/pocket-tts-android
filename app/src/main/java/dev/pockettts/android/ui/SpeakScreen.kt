package dev.pockettts.android.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.pockettts.android.PocketApp
import dev.pockettts.android.data.Catalog
import kotlin.math.roundToInt

private val SAMPLES = listOf(
    "Hello! I'm Pocket TTS, running entirely on your phone. No internet needed.",
    "The quick brown fox jumps over the lazy dog. Then it takes a well-deserved nap.",
    "Notification from Messages: Are we still on for dinner at 7:30? Double tap to reply.",
    "Once upon a time, in a village at the edge of a great forest, there lived a clockmaker who could hear time itself.",
    "Breaking news: scientists confirm that cats do, in fact, understand every word you say. They simply choose not to respond.",
)

@Composable
fun SpeakScreen(app: PocketApp, openModels: () -> Unit) {
    val vm: SpeakViewModel = viewModel()
    val ui by vm.ui.collectAsState()
    val ctx = LocalContext.current
    val statusMap by app.models.status.collectAsState()
    val voicesRev by app.voices.revision.collectAsState()
    val installed = remember(statusMap) { app.models.installed() }
    var bundle by rememberSaveable { mutableStateOf(app.prefs.playgroundBundle) }
    if (bundle == null || installed.none { it.id == bundle }) bundle = installed.firstOrNull()?.id
    val voices = remember(bundle, voicesRev) { bundle?.let { app.voices.voicesFor(it) } ?: emptyList() }
    var voiceId by rememberSaveable { mutableStateOf(app.prefs.playgroundVoice) }
    if (voices.none { it.id == voiceId }) voiceId = bundle?.let { app.engines.resolveVoice(it, null) }
    var advanced by rememberSaveable { mutableStateOf(false) }

    LaunchedEffect(bundle, voiceId) {
        app.prefs.playgroundBundle = bundle; app.prefs.playgroundVoice = voiceId
    }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (installed.isEmpty()) {
            SectionCard {
                Text("Welcome to Pocket TTS", style = MaterialTheme.typography.titleLarge)
                Text("Kyutai's Pocket TTS runs fully on your phone. Download a language model (about 185 MB) to start.")
                Button(onClick = openModels) { Text("Get a model") }
            }
            return@Column
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Picker("Model", installed, installed.firstOrNull { it.id == bundle }, { it.title }, { bundle = it.id }, Modifier.weight(1f))
            Picker("Voice", voices, voices.firstOrNull { it.id == voiceId }, { it.name }, { voiceId = it.id }, Modifier.weight(1f))
        }
        OutlinedTextField(
            value = ui.text, onValueChange = { t -> vm.update { it.copy(text = t) } },
            label = { Text("Text to speak") },
            placeholder = { Text(Catalog.sampleText(bundle ?: "")) },
            modifier = Modifier.fillMaxWidth().heightIn(min = 140.dp),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            SAMPLES.take(3).forEachIndexed { i, s ->
                AssistChip(onClick = { vm.update { it.copy(text = s) } }, label = { Text(listOf("Greeting", "Pangram", "Notification")[i]) })
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            if (!ui.busy) {
                Button(onClick = { if (bundle != null && voiceId != null) vm.speak(bundle!!, voiceId!!) }, enabled = voiceId != null) {
                    Icon(Icons.AutoMirrored.Filled.VolumeUp, null); Spacer(Modifier.width(8.dp)); Text("Speak")
                }
            } else {
                Button(onClick = { vm.stop() }) { Icon(Icons.Default.Stop, null); Spacer(Modifier.width(8.dp)); Text("Stop") }
            }
            FilledTonalButton(onClick = { vm.shareIntent()?.let { ctx.startActivity(android.content.Intent.createChooser(it, "Share audio")) } }, enabled = ui.hasAudio && !ui.busy) {
                Icon(Icons.Default.Share, null); Spacer(Modifier.width(8.dp)); Text("Share WAV")
            }
            if (ui.busy) {
                CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                Text(ui.phase, style = MaterialTheme.typography.bodySmall)
            }
        }
        ui.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        ui.stats?.let { s ->
            SectionCard {
                Text("Last run", style = MaterialTheme.typography.titleSmall)
                Text(
                    "First audio after ${s.firstAudioMs} ms · ${"%.1f".format(s.audioSeconds)} s of speech in ${"%.1f".format(s.totalMs / 1000.0)} s " +
                        "(${"%.1f".format(s.speedFactor)}× real time) · ${s.chunks} chunk(s), ${s.frames} frames",
                    style = MaterialTheme.typography.bodyMedium,
                )
                if (ui.chunks.size > 1) Text("Chunks: " + ui.chunks.joinToString(" | "), style = MaterialTheme.typography.bodySmall)
            }
        }

        TextButton(onClick = { advanced = !advanced }) { Text(if (advanced) "Hide generation settings" else "Generation settings") }
        if (advanced) SectionCard {
            LabeledSlider("Temperature", ui.temperature, 0f..1.5f, { "%.2f".format(it) }, { v -> vm.update { it.copy(temperature = v) } },
                help = "Noise fed to the sampler. 0.3 is the tuned default; higher is more expressive but less stable; 0 is fully deterministic.")
            LabeledSlider("Sampler steps (LSD)", ui.lsdSteps.toFloat(), 1f..8f, { it.roundToInt().toString() }, { v -> vm.update { it.copy(lsdSteps = v.roundToInt()) } }, steps = 6,
                help = "Euler steps of the flow head per frame. The models are trained for 1; more is slower.")
            LabeledSlider("Speed", ui.speed, 0.5f..3f, { "%.2f×".format(it) }, { v -> vm.update { it.copy(speed = v) } },
                help = "Applied after generation with a pitch-preserving time stretch.")
            LabeledSlider("Pitch", ui.pitch, 0.5f..2f, { "%.2f×".format(it) }, { v -> vm.update { it.copy(pitch = v) } })
            LabeledSlider("Frames after end-of-speech", ui.framesAfterEos.toFloat(), -1f..10f, { if (it < 0) "auto" else it.roundToInt().toString() },
                { v -> vm.update { it.copy(framesAfterEos = v.roundToInt()) } }, steps = 10,
                help = "Extra 80 ms frames generated after the model signals the end of a sentence.")
            LabeledSlider("First packet (frames)", ui.firstChunkFrames.toFloat(), 1f..8f, { "${it.roundToInt()} (${it.roundToInt() * 80} ms)" },
                { v -> vm.update { it.copy(firstChunkFrames = v.roundToInt()) } }, steps = 6,
                help = "Smaller starts playback sooner; larger is more robust on slow phones.")
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Fixed seed (${ui.seed})", modifier = Modifier.weight(1f))
                TextButton(onClick = { vm.update { it.copy(seed = (0L..99999L).random()) } }, enabled = ui.fixedSeed) { Text("Reroll") }
                Switch(checked = ui.fixedSeed, onCheckedChange = { c -> vm.update { it.copy(fixedSeed = c) } })
            }
            TextButton(onClick = { vm.update { SpeakUi(text = it.text) } }) { Text("Reset to defaults") }
        }
        SectionTitle("More samples")
        SAMPLES.drop(3).forEach { s -> TextButton(onClick = { vm.update { it.copy(text = s) } }) { Text(s, maxLines = 2) } }
    }
}
