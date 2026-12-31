package dev.pockettts.android.ui

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.ContextCompat
import dev.pockettts.android.PocketApp
import dev.pockettts.android.audio.AudioDecoder
import dev.pockettts.android.audio.PcmPlayer
import dev.pockettts.android.audio.VoiceRecorder
import dev.pockettts.android.data.Catalog
import dev.pockettts.android.data.VoiceOrigin
import dev.pockettts.core.Audio
import dev.pockettts.core.PocketTtsEngine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

private const val RECORD_SCRIPT =
    "Read this aloud in your normal voice: \"I'd like to try something new today. The weather is lovely, " +
        "so maybe we could take a walk by the river, grab a coffee, and talk about our plans for the summer.\""

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CreateVoiceDialog(app: PocketApp, bundle: String, mode: CreateMode, onDismiss: () -> Unit) {
    val lab = remember { VoiceLab(app) }
    val scope = rememberCoroutineScope()
    val ctx = LocalContext.current
    var draft by remember { mutableStateOf<VoiceDraft?>(null) }
    var working by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var consent by remember { mutableStateOf(false) }
    var token by remember { mutableStateOf<PocketTtsEngine.CancelToken?>(null) }
    val needsConsent = mode == CreateMode.RECORD || mode == CreateMode.IMPORT

    DisposableEffect(Unit) { onDispose { token?.cancel() } }

    fun run(label: String, block: (PocketTtsEngine.CancelToken) -> VoiceDraft) {
        // Not newJob(): that one ends as soon as a screen reader speaks, and it reads out [label].
        val t = PocketTtsEngine.CancelToken(); token = t
        working = label; error = null
        scope.launch {
            try {
                val made = withContext(Dispatchers.Default) { block(t) }
                if (!t.isCancelled) draft = made
            } catch (e: Throwable) {
                if (!t.isCancelled) error = e.message ?: e.toString()
            } finally {
                if (token === t) working = null
            }
        }
    }

    Dialog(onDismissRequest = { token?.cancel(); onDismiss() }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize()) {
            Scaffold(topBar = {
                TopAppBar(
                    title = { Text(mode.title) },
                    navigationIcon = { IconButton(onClick = { token?.cancel(); onDismiss() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Close") } },
                )
            }) { pad ->
                Column(
                    Modifier.padding(pad).fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text(mode.blurb, style = MaterialTheme.typography.bodyLarge)
                    if (needsConsent) {
                        SectionCard {
                            Text(
                                "Only clone a voice with the explicit consent of its owner. Using cloned voices to impersonate or deceive " +
                                    "is prohibited by the model's terms. Recordings stay on this phone.",
                                style = MaterialTheme.typography.bodyMedium,
                            )
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Checkbox(checked = consent, onCheckedChange = { consent = it })
                                Text("This is my voice, or I have the speaker's permission.")
                            }
                        }
                    }
                    val d = draft
                    if (d == null) {
                        when (mode) {
                            CreateMode.RECORD -> RecordPane(enabled = consent && working == null) { audio ->
                                run("Cloning voice…") { lab.clone(bundle, audio, VoiceOrigin.RECORDED) }
                            }
                            CreateMode.IMPORT -> {
                                val picker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
                                    if (uri != null) run("Decoding and cloning…") {
                                        lab.clone(bundle, AudioDecoder.decode(ctx, uri), VoiceOrigin.IMPORTED, uri.lastPathSegment?.substringAfterLast('/') ?: "")
                                    }
                                }
                                Text("Use 5–15 seconds of clean speech from one person. Noise and room echo are cloned too.")
                                Button(onClick = { picker.launch("audio/*") }, enabled = consent && working == null) { Text("Choose audio file") }
                            }
                            CreateMode.LIBRARY -> {
                                Text("These are the public recordings Kyutai's built-in voices were made from. Cloning one gives an editable copy you can remix, blend, and use with any language model.")
                                Catalog.kyutaiVoices.filter { it.origin != null }.forEach { v ->
                                    ListItem(
                                        headlineContent = { Text(v.label) },
                                        supportingContent = { Text(v.origin!!) },
                                        trailingContent = {
                                            TextButton(onClick = { run("Downloading ${v.label}…") { lab.cloneFromLibrary(bundle, v.key) } }, enabled = working == null) { Text("Clone") }
                                        },
                                    )
                                }
                            }
                            CreateMode.REMIX -> RemixPane(app, bundle, enabled = working == null) { base, st, variation, seed ->
                                run("Rendering and re-cloning…") { t -> lab.remix(bundle, base, st, variation, seed, t) }
                            }
                            CreateMode.BLEND -> BlendPane(app, bundle, enabled = working == null) { a, b, w, seed ->
                                run("Blending voices…") { t -> lab.blend(bundle, a, b, w, seed, t) }
                            }
                        }
                    } else {
                        ReviewPane(app, lab, d, consent, onRetry = { draft = null }, onSaved = onDismiss)
                    }
                    working?.let {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }) {
                            CircularProgressIndicator(Modifier.size(24.dp)); Text(it)
                            TextButton(onClick = { token?.cancel(); working = null }) { Text("Cancel") }
                        }
                    }
                    error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                }
            }
        }
    }
}

@Composable
private fun RecordPane(enabled: Boolean, onDone: (Audio) -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val recorder = remember { VoiceRecorder() }
    var recording by remember { mutableStateOf(false) }
    var level by remember { mutableFloatStateOf(0f) }
    var seconds by remember { mutableFloatStateOf(0f) }
    var take by remember { mutableStateOf<Audio?>(null) }
    var err by remember { mutableStateOf<String?>(null) }
    val perm = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok -> if (!ok) err = "Microphone permission is needed to record." }
    DisposableEffect(Unit) { onDispose { recorder.stop() } }

    fun start() {
        if (ContextCompat.checkSelfPermission(ctx, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            perm.launch(Manifest.permission.RECORD_AUDIO); return
        }
        recording = true; take = null; err = null
        scope.launch {
            try {
                take = withContext(Dispatchers.IO) { recorder.record(20) { l, s -> level = l; seconds = s } }
            } catch (e: Throwable) {
                err = e.message
            } finally {
                recording = false
            }
        }
    }

    Text(RECORD_SCRIPT, style = MaterialTheme.typography.bodyMedium)
    LinearProgressIndicator(progress = { (level * 6).coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth())
    Text(if (recording) "Recording… %.1f s (aim for 8–15 s)".format(seconds) else take?.let { "Recorded %.1f s".format(it.durationSec) } ?: "Quiet room, phone ~20 cm from your mouth.")
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        if (!recording) Button(onClick = { start() }, enabled = enabled) { Text(if (take == null) "Start recording" else "Record again") }
        else Button(onClick = { recorder.stop() }) { Text("Stop") }
        take?.let { a ->
            OutlinedButton(onClick = { scope.launch(Dispatchers.Default) { PcmPlayer.playBlocking(a) } }, enabled = !recording) { Text("Play back") }
            FilledTonalButton(onClick = { onDone(a) }, enabled = enabled && !recording) { Text("Clone it") }
        }
    }
    err?.let { Text(it, color = MaterialTheme.colorScheme.error) }
}

@Composable
private fun RemixPane(app: PocketApp, bundle: String, enabled: Boolean, onGo: (String, Float, Float, Long) -> Unit) {
    val voices = remember { app.voices.voicesFor(bundle) }
    var base by remember { mutableStateOf(voices.firstOrNull()?.id) }
    var semis by remember { mutableFloatStateOf(-3f) }
    var variation by remember { mutableFloatStateOf(0.7f) }
    var seed by remember { mutableStateOf((0L..99999L).random()) }
    Picker("Start from", voices, voices.firstOrNull { it.id == base }, { it.name }, { base = it.id })
    LabeledSlider("Pitch & size", semis, -8f..8f, { "%+.1f semitones".format(it) }, { semis = (it * 2).roundToInt() / 2f },
        help = "Negative: deeper, larger-sounding speaker. Positive: higher, smaller.")
    LabeledSlider("Variation", variation, 0.2f..1.3f, { "%.2f".format(it) }, { variation = it },
        help = "Sampling temperature used while rendering the voice; higher drifts further from the original.")
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Button(onClick = { base?.let { onGo(it, semis, variation, seed) } }, enabled = enabled && base != null) { Text("Create remix") }
        OutlinedButton(onClick = { seed = (0L..99999L).random() }) { Text("New seed ($seed)") }
    }
}

@Composable
private fun BlendPane(app: PocketApp, bundle: String, enabled: Boolean, onGo: (String, String, Float, Long) -> Unit) {
    val voices = remember { app.voices.voicesFor(bundle) }
    var a by remember { mutableStateOf(voices.getOrNull(0)?.id) }
    var b by remember { mutableStateOf(voices.getOrNull(1)?.id) }
    var w by remember { mutableFloatStateOf(0.5f) }
    Text("Experimental: both voices read the same text, then their speaker embeddings are interpolated frame by frame.")
    if (voices.size < 2) Text("You need at least two voices: download another built-in voice first.", color = MaterialTheme.colorScheme.error)
    Picker("Voice A", voices, voices.firstOrNull { it.id == a }, { it.name }, { a = it.id })
    Picker("Voice B", voices, voices.firstOrNull { it.id == b }, { it.name }, { b = it.id })
    LabeledSlider("Mix", w, 0f..1f, { "${(100 - it * 100).roundToInt()}% A · ${(it * 100).roundToInt()}% B" }, { w = it })
    Button(onClick = { onGo(a!!, b!!, w, 1234L) }, enabled = enabled && a != null && b != null && a != b) { Text("Blend") }
}

@Composable
private fun ReviewPane(app: PocketApp, lab: VoiceLab, draft: VoiceDraft, consent: Boolean, onRetry: () -> Unit, onSaved: () -> Unit) {
    val scope = rememberCoroutineScope()
    var name by remember { mutableStateOf(draft.note.substringBefore(',').removePrefix("from ").ifBlank { "My voice" }.let { if (draft.origin == VoiceOrigin.REMIX) "$it remix" else it }) }
    var text by remember { mutableStateOf(Catalog.sampleText(draft.bundle)) }
    var token by remember { mutableStateOf<PocketTtsEngine.CancelToken?>(null) }
    var speaking by remember { mutableStateOf(false) }
    DisposableEffect(Unit) { onDispose { token?.cancel() } }

    SectionCard {
        Text("New voice ready", style = MaterialTheme.typography.titleMedium)
        Text("${draft.embedding.frames} frames from %.1f s of audio · ${draft.note}".format(draft.reference.durationSec), style = MaterialTheme.typography.bodySmall)
    }
    OutlinedTextField(text, { text = it }, label = { Text("Preview text") }, modifier = Modifier.fillMaxWidth())
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Button(onClick = {
            if (speaking) { token?.cancel(); return@Button }
            val t = app.engines.newJob(); token = t; speaking = true
            scope.launch {
                runCatching { withContext(Dispatchers.Default) { lab.preview(draft, text, t) } }
                speaking = false
            }
        }) { Text(if (speaking) "Stop" else "Preview") }
        OutlinedButton(onClick = { scope.launch(Dispatchers.Default) { PcmPlayer.playBlocking(draft.reference) } }) { Text("Reference clip") }
    }
    OutlinedTextField(name, { name = it }, label = { Text("Name") }, singleLine = true, modifier = Modifier.fillMaxWidth())
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Button(onClick = { token?.cancel(); lab.save(draft, name, consent); onSaved() }, enabled = name.isNotBlank()) { Text("Save voice") }
        TextButton(onClick = { token?.cancel(); onRetry() }) { Text("Start over") }
    }
}
