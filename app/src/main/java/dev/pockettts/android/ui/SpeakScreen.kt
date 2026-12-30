package dev.pockettts.android.ui

import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Replay
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.pockettts.android.PocketApp
import dev.pockettts.android.data.BundleSpec
import dev.pockettts.android.data.Catalog
import dev.pockettts.android.data.SpeakText
import dev.pockettts.android.data.BundleStatus
import dev.pockettts.android.data.SystemVoices
import dev.pockettts.android.data.VoiceList
import dev.pockettts.android.data.VoiceRow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

/** The playground: a voice, a text and a Speak button that stays in reach at the bottom. */
@Composable
fun SpeakScreen(app: PocketApp, openModels: () -> Unit, openVoices: () -> Unit) {
    val vm: SpeakViewModel = viewModel()
    val ui by vm.ui.collectAsState()
    val statusMap by app.models.status.collectAsState()
    val voicesRev by app.voices.revision.collectAsState()
    val prefsRev by app.prefs.changes.collectAsState()
    val installed = remember(statusMap) { app.models.installed() }
    val updates by app.models.updates.collectAsState()
    var choosingVoice by rememberSaveable { mutableStateOf(false) }

    if (installed.isEmpty()) {
        Column(Modifier.padding(16.dp)) {
            SectionCard {
                Text("Welcome to Pocket TTS", style = MaterialTheme.typography.titleLarge)
                Text("Kyutai's Pocket TTS runs fully on your phone. Download a language model (56 to 440 MB) to start.")
                Button(onClick = openModels) { Text("Get a model") }
            }
        }
        return
    }

    var rows by remember { mutableStateOf<List<VoiceRow>?>(null) }
    LaunchedEffect(installed, voicesRev, prefsRev) {
        rows = withContext(Dispatchers.IO) { VoiceList.load(installed, app.voices) { app.engines.resolveVoice(it, null) } }.filter { it.onPhone }
    }
    val spec = remember(installed, prefsRev) { installed.firstOrNull { it.id == app.prefs.playgroundBundle } ?: installed.first() }
    val voice = remember(rows, spec, prefsRev) {
        val usable = rows.orEmpty().filter { spec in it.models }
        usable.firstOrNull { it.voiceId == app.prefs.playgroundVoice } ?: usable.firstOrNull { spec in it.defaultFor } ?: usable.firstOrNull()
    }

    Column(Modifier.fillMaxSize().imePadding()) {
        Column(
            Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (updates[spec.id] == BundleStatus.NotInstalled) SectionCard {
                Text("There is a better ${SystemVoices.modelLabel(spec)} model. It misreads fewer words, and its built-in voices no longer cut off.")
                Button(onClick = openModels) { Text("Open Models to update") }
            }
            VoiceCard(spec, voice, loading = rows == null) { choosingVoice = true }
            TextInput(vm.text, vm::write, spec)
            SoundSettings(ui, vm)
        }
        SpeakBar(ui, vm, canSpeak = voice != null) { voice?.let { vm.speak(spec.id, it.voiceId) } }
    }

    if (choosingVoice) VoicePicker(
        installed, rows.orEmpty(), spec, voice, onDismiss = { choosingVoice = false },
        onPick = { s, v -> choosingVoice = false; vm.stop(); app.prefs.playgroundBundle = s.id; app.prefs.playgroundVoice = v.voiceId },
        onMore = { choosingVoice = false; openVoices() },
    )
}

/** Who speaks, and in which language. Opens the voice list. */
@Composable
private fun VoiceCard(spec: BundleSpec, voice: VoiceRow?, loading: Boolean, onClick: () -> Unit) {
    Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainer) {
        ListItem(
            headlineContent = { Text(voice?.name ?: if (loading) "Loading voices…" else "Choose a voice", maxLines = 1, overflow = TextOverflow.Ellipsis) },
            supportingContent = { Text(listOfNotNull(SystemVoices.modelLabel(spec), voice?.about).joinToString(" · "), maxLines = 1, overflow = TextOverflow.Ellipsis) },
            leadingContent = voice?.let { { Avatar(it) } },
            trailingContent = { Icon(Icons.Default.ArrowDropDown, null) },
            colors = ListItemDefaults.colors(containerColor = Color.Transparent),
            modifier = Modifier.clickable(onClickLabel = "choose another voice", role = Role.Button, onClick = onClick),
        )
    }
}

@Composable
private fun TextInput(text: String, onText: (String) -> Unit, spec: BundleSpec) {
    val clipboard = LocalClipboard.current
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    OutlinedTextField(
        text, onText, label = { Text("Text to speak") }, placeholder = { Text(Catalog.sampleText(spec.id)) },
        minLines = 5, shape = MaterialTheme.shapes.large, modifier = Modifier.fillMaxWidth(),
    )
    Row {
        Box {
            var open by remember { mutableStateOf(false) }
            TextButton(onClick = { open = true }) { Text("Examples"); Icon(Icons.Default.ArrowDropDown, null) }
            DropdownMenu(open, { open = false }) {
                SpeakText.examples(spec.id).forEach { e -> DropdownMenuItem(text = { Text(e.title) }, onClick = { open = false; onText(e.text) }) }
            }
        }
        Spacer(Modifier.weight(1f))
        if (text.isEmpty()) TextButton(onClick = {
            scope.launch {
                val clip = clipboard.getClipEntry()?.clipData
                if (clip != null && clip.itemCount > 0) onText(clip.getItemAt(0).coerceToText(ctx).toString())
            }
        }) { Text("Paste") }
        else TextButton(onClick = { onText("") }) { Text("Clear") }
    }
}

@Composable
private fun SoundSettings(ui: SpeakUi, vm: SpeakViewModel) {
    val s = ui.settings
    var more by rememberSaveable { mutableStateOf(false) }
    fun fine(v: Float) = (v * 20).roundToInt() / 20f
    LabeledSlider("Speed", s.speed, 0.5f..3f, { "%.2f×".format(it) }, { v -> vm.set { it.copy(speed = fine(v)) } })
    LabeledSlider("Pitch", s.pitch, 0.5f..2f, { "%.2f×".format(it) }, { v -> vm.set { it.copy(pitch = fine(v)) } })
    TextButton(onClick = { more = !more }, modifier = Modifier.semantics { stateDescription = if (more) "Expanded" else "Collapsed" }) {
        Text("More settings")
        Icon(if (more) Icons.Default.ExpandLess else Icons.Default.ExpandMore, null)
    }
    if (!more) return
    SectionCard {
        LabeledSlider("Expressiveness", s.temperature, 0f..1.5f, { "%.2f".format(it) }, { v -> vm.set { it.copy(temperature = fine(v)) } },
            help = "The model's temperature. 0.3 is the tuned default; higher is livelier but less stable, 0 sounds the same every time.")
        Row(
            Modifier.fillMaxWidth().toggleable(s.fixedSeed, role = Role.Switch) { on -> vm.set { it.copy(fixedSeed = on) } }.heightIn(min = 48.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text("Same delivery every time")
                Text("Seed ${s.seed}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Switch(s.fixedSeed, null)
        }
        if (s.fixedSeed) TextButton(onClick = { vm.set { it.copy(seed = (0L..99999L).random()) } }) { Text("Try another delivery") }
        LabeledSlider("Sampler steps", s.lsdSteps.toFloat(), 1f..8f, { it.roundToInt().toString() }, { v -> vm.set { it.copy(lsdSteps = v.roundToInt()) } }, steps = 6,
            help = "LSD steps of the flow head per frame. The models are trained for 1; more is slower.")
        LabeledSlider("Pause after each part", s.framesAfterEos.toFloat(), -1f..10f, { if (it < 0) "automatic" else "${it.roundToInt() * 80} ms" },
            { v -> vm.set { it.copy(framesAfterEos = v.roundToInt()) } }, steps = 10,
            help = "Extra 80 ms frames generated after the model signals the end of speech.")
        LabeledSlider("First packet", s.firstChunkFrames.toFloat(), 1f..8f, { "${it.roundToInt() * 80} ms" },
            { v -> vm.set { it.copy(firstChunkFrames = v.roundToInt()) } }, steps = 6,
            help = "Smaller starts sooner; larger is safer on slow phones.")
        TextButton(onClick = { vm.set { SpeakSettings() } }) { Text("Reset all settings") }
        ui.result?.let { r ->
            Text("Last run", style = MaterialTheme.typography.titleSmall)
            Text(
                // Not the total time: generating waits for the playback.
                "First audio after ${r.stats.firstAudioMs} ms. ${r.stats.frames} frames, computed in " +
                    "${"%.1f".format((r.stats.lmMs + r.stats.flowMs + r.stats.decodeMs) / 1000.0)} s." +
                    if (r.chunks.size > 1) " Spoken in ${r.chunks.size} parts: ${r.chunks.joinToString(" | ")}" else "",
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }
}

/** Speak or Stop, and what can be done with the finished audio. */
@Composable
private fun SpeakBar(ui: SpeakUi, vm: SpeakViewModel, canSpeak: Boolean, onSpeak: () -> Unit) {
    val ctx = LocalContext.current
    val focus = LocalFocusManager.current
    val scope = rememberCoroutineScope()
    val result = ui.result
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("audio/wav")) { uri ->
        val r = vm.ui.value.result
        if (uri != null) scope.launch {
            try { vm.save(r ?: error("the audio is gone, speak it again"), uri) } catch (e: Exception) { vm.fail("Could not save: ${e.message}") }
        }
    }
    Surface(color = MaterialTheme.colorScheme.surfaceContainerLow) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            ui.error?.let { Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Assertive }) }
            val status = when {
                ui.busy && result == null -> ui.phase.label
                result != null -> "${"%.1f".format(result.seconds)} s of speech, started after ${result.stats.firstAudioMs} ms"
                else -> null
            }
            if (status != null) Text(status, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                // One button that changes, so a screen reader stays on it.
                Button(
                    onClick = { if (ui.busy) vm.stop() else { focus.clearFocus(); onSpeak() } }, enabled = canSpeak || ui.busy,
                    modifier = Modifier.weight(1f).heightIn(min = 56.dp).semantics {
                        // Not while speaking: the screen reader would talk over the voice.
                        if (ui.phase == SpeakPhase.LOADING || ui.phase == SpeakPhase.PREPARING) stateDescription = ui.phase.label
                    },
                ) {
                    when (ui.phase) {
                        SpeakPhase.IDLE -> Icon(Icons.AutoMirrored.Filled.VolumeUp, null)
                        SpeakPhase.SPEAKING -> Icon(Icons.Default.Stop, null)
                        else -> CircularProgressIndicator(Modifier.size(20.dp).clearAndSetSemantics {}, color = LocalContentColor.current, strokeWidth = 2.dp)
                    }
                    Spacer(Modifier.width(8.dp))
                    Text(if (ui.busy) "Stop" else "Speak", style = MaterialTheme.typography.titleMedium)
                }
                if (result != null) {
                    FilledTonalIconButton(onClick = vm::replay, enabled = !ui.busy) { Icon(Icons.Default.Replay, "Play again") }
                    FilledTonalIconButton(onClick = { save.launch("${SpeakText.audioName(result.text)}.wav") }) { Icon(Icons.Default.Save, "Save audio") }
                    FilledTonalIconButton(onClick = {
                        scope.launch {
                            try { ctx.startActivity(Intent.createChooser(vm.shareIntent(result), "Share audio")) } catch (e: Exception) { vm.fail("Could not share: ${e.message}") }
                        }
                    }) { Icon(Icons.Default.Share, "Share audio") }
                }
            }
        }
    }
}

/** The voices on the phone, one language at a time. */
@Composable
private fun VoicePicker(
    installed: List<BundleSpec>, rows: List<VoiceRow>, current: BundleSpec, voice: VoiceRow?,
    onDismiss: () -> Unit, onPick: (BundleSpec, VoiceRow) -> Unit, onMore: () -> Unit,
) {
    var language by rememberSaveable { mutableStateOf(current.id) }
    val spec = installed.firstOrNull { it.id == language } ?: current
    val usable = rows.filter { spec in it.models }
    Sheet("Choose a voice", "Voices on this phone", onDismiss) {
        if (installed.size > 1) FlowRow(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            installed.forEach { s -> FilterChip(s == spec, { language = s.id }, { Text(SystemVoices.modelLabel(s)) }) }
        }
        usable.forEach { v ->
            val selected = spec == current && v.voiceId == voice?.voiceId
            ListItem(
                headlineContent = { Text(v.name) }, supportingContent = { Text(v.about) }, leadingContent = { Avatar(v) },
                trailingContent = { RadioButton(selected, null) }, colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                modifier = Modifier.selectable(selected, role = Role.RadioButton) { onPick(spec, v) },
            )
        }
        if (usable.isEmpty()) SheetText("No voice for this language is on the phone yet.")
        SheetItem(Icons.Default.Search, "Find more voices", "Download, record or import one in the Voices tab", onClick = onMore)
    }
}
