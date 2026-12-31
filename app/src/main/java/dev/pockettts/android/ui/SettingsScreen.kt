package dev.pockettts.android.ui

import android.content.ActivityNotFoundException
import android.content.Intent
import android.provider.Settings
import android.speech.tts.TextToSpeech
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import dev.pockettts.android.PocketApp
import dev.pockettts.android.data.Updater
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

@Composable
fun SettingsScreen(app: PocketApp, onUpdate: () -> Unit) {
    val ctx = LocalContext.current
    val prefsRev by app.prefs.changes.collectAsState()
    val status by app.models.status.collectAsState()
    var isDefault by remember { mutableStateOf(false) }
    var testTts by remember { mutableStateOf<TextToSpeech?>(null) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle

    DisposableEffect(lifecycle) {
        val obs = LifecycleEventObserver { _, e ->
            if (e == Lifecycle.Event.ON_RESUME) {
                isDefault = runCatching { Settings.Secure.getString(ctx.contentResolver, "tts_default_synth") == ctx.packageName }.getOrDefault(false)
            }
        }
        lifecycle.addObserver(obs)
        onDispose { lifecycle.removeObserver(obs); testTts?.shutdown() }
    }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        SectionTitle("System voice")
        SectionCard {
            Text(
                if (isDefault) "Pocket TTS is your preferred engine. TalkBack and other apps speak with it."
                else "To use Pocket TTS with TalkBack and other apps, pick it as the preferred engine in Android's text-to-speech settings.",
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = {
                    try { ctx.startActivity(Intent("com.android.settings.TTS_SETTINGS").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                    catch (_: ActivityNotFoundException) { ctx.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
                }) { Text("Open TTS settings") }
                OutlinedButton(onClick = {
                    testTts?.shutdown()
                    var tts: TextToSpeech? = null
                    tts = TextToSpeech(ctx, { s ->
                        if (s == TextToSpeech.SUCCESS) tts?.speak("This is the system voice, served by Pocket TTS.", TextToSpeech.QUEUE_FLUSH, null, "test")
                    }, ctx.packageName)
                    testTts = tts
                }, enabled = status.values.any { it == dev.pockettts.android.data.BundleStatus.Installed }) { Text("Test") }
            }
            Text("The default voice of each model is the starred one on the Voices tab.", style = MaterialTheme.typography.bodySmall)
        }

        SectionTitle("Screen reader tuning")
        SectionCard {
            val rate = remember(prefsRev) { app.prefs.systemRateScale }
            LabeledSlider("Extra speed", rate, 0.5f..2.5f, { "%.2f×".format(it) }, { app.prefs.systemRateScale = (it * 20).roundToInt() / 20f },
                help = "Multiplies the speech rate set in Android or TalkBack. Pitch-preserving.")
            val temp = remember(prefsRev) { app.prefs.systemTemperature }
            LabeledSlider("Temperature", temp, 0f..1f, { "%.2f".format(it) }, { app.prefs.systemTemperature = (it * 20).roundToInt() / 20f },
                help = "Lower is steadier and more monotone; 0.3 is the model default.")
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Consistent delivery")
                    Text("Same text always sounds the same (seeded by the text).", style = MaterialTheme.typography.bodySmall)
                }
                Switch(checked = remember(prefsRev) { app.prefs.systemDeterministic }, onCheckedChange = { app.prefs.systemDeterministic = it })
            }
        }

        SectionTitle("Performance")
        SectionCard {
            val threads = remember(prefsRev) { app.prefs.lmThreads }
            LabeledSlider("Transformer threads", threads.toFloat(), 1f..8f, { it.roundToInt().toString() }, { app.prefs.lmThreads = it.roundToInt() }, steps = 6,
                help = "CPU threads for the language model. 4 suits most phones. Applies on next model load.")
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Int8 audio decoder")
                    Text("Smaller and maybe faster, slightly lower fidelity.", style = MaterialTheme.typography.bodySmall)
                }
                Switch(checked = remember(prefsRev) { app.prefs.int8Decoder }, onCheckedChange = { app.prefs.int8Decoder = it; app.engines.release() })
            }
            OutlinedButton(onClick = { app.engines.release() }) { Text("Reload model") }
        }

        SectionTitle("Updates")
        SectionCard { UpdateSettings(app, onUpdate) }

        SectionTitle("About")
        SectionCard {
            Text("Pocket TTS for Android — an unofficial on-device port.", style = MaterialTheme.typography.titleSmall)
            Text(
                "Model: Kyutai Pocket TTS (code MIT, weights CC BY 4.0). ONNX export: KevinAHM/pocket-tts-onnx. " +
                    "Built-in voices: kyutai/tts-voices (see their licences). Inference: ONNX Runtime.",
                style = MaterialTheme.typography.bodySmall,
            )
            Text(
                "Prohibited use: voice impersonation or cloning without explicit and lawful consent; misinformation or deception, " +
                    "including presenting generated audio as genuine recordings of real people; and any unlawful, harmful, harassing or " +
                    "privacy-invasive content.",
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }
}

@Composable
private fun UpdateSettings(app: PocketApp, onUpdate: () -> Unit) {
    val prefsRev by app.prefs.changes.collectAsState()
    val state by app.updater.state.collectAsState()
    val scope = rememberCoroutineScope()
    val checking = state.phase == Updater.Phase.CHECKING
    val found = state.update
    Text("You have version ${app.updater.installed}.")
    val news = when {
        checking -> "Checking…"
        found != null -> "Version ${found.version} is available."
        state.phase == Updater.Phase.UP_TO_DATE -> "This is the newest version."
        else -> state.error
    }
    if (news != null) Text(
        news, Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        color = if (state.error != null && found == null) MaterialTheme.colorScheme.error else Color.Unspecified,
    )
    if (found != null) Button(onClick = onUpdate) { Text("See what's new") }
    else OutlinedButton(onClick = {
        val check = app.updater.check()
        scope.launch { check?.join(); if (app.updater.state.value.update != null) onUpdate() }
    }, enabled = !checking) { Text("Check for updates") }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text("Check when the app opens")
            Text("Asks GitHub for the list of releases. Nothing about you or your voices is sent.", style = MaterialTheme.typography.bodySmall)
        }
        Switch(checked = remember(prefsRev) { app.prefs.checkForUpdates }, onCheckedChange = { app.prefs.checkForUpdates = it })
    }
}
