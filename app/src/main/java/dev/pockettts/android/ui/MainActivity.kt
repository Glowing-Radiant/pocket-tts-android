package dev.pockettts.android.ui

import android.content.ContentResolver
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.speech.tts.TextToSpeech
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.RecordVoiceOver
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.core.content.IntentCompat
import dev.pockettts.android.PocketApp
import dev.pockettts.android.data.Updater
import kotlinx.coroutines.flow.first

private enum class Tab(val label: String, val icon: ImageVector) {
    SPEAK("Speak", Icons.Default.GraphicEq),
    VOICES("Voices", Icons.Default.RecordVoiceOver),
    MODELS("Models", Icons.Default.Download),
    SETTINGS("Settings", Icons.Default.Settings),
}

class MainActivity : ComponentActivity() {
    @OptIn(ExperimentalMaterial3Api::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val app = application as PocketApp
        // Only on a fresh start: after a rotation the saved state knows whether it was dealt with.
        val opened = if (savedInstanceState == null) fileIn(intent) else null
        val start = when {
            opened != null -> Tab.VOICES
            intent?.action == TextToSpeech.Engine.ACTION_INSTALL_TTS_DATA || app.models.installed().isEmpty() -> Tab.MODELS
            intent?.action == null -> Tab.SETTINGS // opened from the engine's settings gear
            else -> Tab.SPEAK
        }
        // Someone who opened a file came for something else. The service never gets here, so speaking does not go online.
        val lookForUpdate = savedInstanceState == null && opened == null && app.prefs.checkForUpdates
        if (lookForUpdate) app.updater.check(quiet = true)
        setContent {
            PocketTheme {
                var tab by rememberSaveable { mutableIntStateOf(start.ordinal) }
                val tabStates = rememberSaveableStateHolder()
                var importing by rememberSaveable { mutableStateOf(opened) }
                var showUpdate by rememberSaveable { mutableStateOf(false) }
                if (lookForUpdate) LaunchedEffect(Unit) {
                    val found = app.updater.state.first { it.phase != Updater.Phase.CHECKING }.update
                    if (found != null && found.version != app.prefs.skippedUpdate) showUpdate = true
                }
                var expectModel by rememberSaveable { mutableStateOf(false) }
                Scaffold(
                    topBar = { TopAppBar(title = { Text("Pocket TTS · ${Tab.entries[tab].label}") }) },
                    bottomBar = {
                        NavigationBar {
                            Tab.entries.forEach { t ->
                                NavigationBarItem(
                                    selected = tab == t.ordinal, onClick = { tab = t.ordinal },
                                    icon = { Icon(t.icon, contentDescription = null) }, label = { Text(t.label) },
                                )
                            }
                        }
                    },
                ) { pad ->
                    Box(Modifier.padding(pad).consumeWindowInsets(pad)) {
                        // Keeps each tab's filters and scroll position while another tab is open.
                        tabStates.SaveableStateProvider(tab) { when (Tab.entries[tab]) {
                            Tab.SPEAK -> SpeakScreen(app, { tab = Tab.MODELS.ordinal }, { tab = Tab.VOICES.ordinal })
                            Tab.VOICES -> VoicesScreen(app, { tab = Tab.MODELS.ordinal }, { expectModel = false; importing = it })
                            Tab.MODELS -> ModelsScreen(app) { expectModel = true; importing = it }
                            Tab.SETTINGS -> SettingsScreen(app) { showUpdate = true }
                        } }
                    }
                }
                importing?.let { uri -> ImportDialog(app, uri, expectModel) { importing = null } }
                if (showUpdate) UpdateDialog(app) { showUpdate = false }
            }
        }
    }

    /** The file another app asked us to open or shared with us. */
    private fun fileIn(intent: Intent?): Uri? = when (intent?.action) {
        Intent.ACTION_VIEW -> intent.data
        Intent.ACTION_SEND -> IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)
        else -> null
    }?.takeIf { it.scheme == ContentResolver.SCHEME_CONTENT }
}
