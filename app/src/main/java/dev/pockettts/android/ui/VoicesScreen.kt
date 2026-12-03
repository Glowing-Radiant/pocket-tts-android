package dev.pockettts.android.ui

import android.content.Intent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Blender
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.FileOpen
import androidx.compose.material.icons.filled.LibraryMusic
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.StarBorder
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ElevatedAssistChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import dev.pockettts.android.PocketApp
import dev.pockettts.android.data.Catalog
import dev.pockettts.core.PocketTtsEngine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

enum class CreateMode(val title: String, val icon: ImageVector, val blurb: String) {
    RECORD("Record", Icons.Default.Mic, "Clone from 5–15 s of your microphone"),
    IMPORT("Import file", Icons.Default.FileOpen, "Clone from an audio file"),
    LIBRARY("Kyutai library", Icons.Default.LibraryMusic, "Editable copy of a built-in voice"),
    REMIX("Remix", Icons.Default.Tune, "Shift pitch & character of a voice"),
    BLEND("Blend", Icons.Default.Blender, "Mix two voices together"),
}

@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
fun VoicesScreen(app: PocketApp, openModels: () -> Unit) {
    val statusMap by app.models.status.collectAsState()
    val rev by app.voices.revision.collectAsState()
    val prefsRev by app.prefs.changes.collectAsState()
    val installed = remember(statusMap) { app.models.installed() }
    var bundle by rememberSaveable { mutableStateOf(app.prefs.playgroundBundle) }
    if (bundle == null || installed.none { it.id == bundle }) bundle = installed.firstOrNull()?.id
    val scope = rememberCoroutineScope()
    val ctx = LocalContext.current
    var creating by remember { mutableStateOf<CreateMode?>(null) }
    var playing by remember { mutableStateOf<String?>(null) }
    var token by remember { mutableStateOf<PocketTtsEngine.CancelToken?>(null) }
    var busyKey by remember { mutableStateOf<String?>(null) }
    var message by remember { mutableStateOf<String?>(null) }
    var renaming by remember { mutableStateOf<Pair<String, String>?>(null) }
    var deleting by remember { mutableStateOf<String?>(null) }

    if (installed.isEmpty() || bundle == null) {
        Column(Modifier.padding(16.dp)) {
            SectionCard {
                Text("No model installed yet.")
                TextButton(onClick = openModels) { Text("Download a model") }
            }
        }
        return
    }
    val b = bundle!!
    val spec = Catalog.bundle(b)!!
    val custom = remember(rev, b) { if (spec.canClone) app.voices.customMetas() else emptyList() }
    val defaultVoice = remember(b, rev, prefsRev) { app.engines.resolveVoice(b, null) }

    fun play(voiceId: String) {
        token?.cancel()
        if (playing == voiceId) { playing = null; return }
        val t = app.engines.newJob()
        token = t; playing = voiceId
        scope.launch {
            try {
                withContext(Dispatchers.Default) { VoiceLab(app).previewSaved(b, voiceId, Catalog.sampleText(b), t) }
            } catch (e: Throwable) {
                message = e.message
            } finally {
                if (token === t) playing = null
            }
        }
    }

    LazyColumn(Modifier.fillMaxSize(), contentPadding = androidx.compose.foundation.layout.PaddingValues(16.dp)) {
        item {
            Picker("Model", installed, installed.first { it.id == b }, { it.title }, { bundle = it.id })
            message?.let { Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(top = 8.dp)) }
            if (spec.canClone) {
                SectionTitle("Create a voice")
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    CreateMode.entries.forEach { m ->
                        ElevatedAssistChip(onClick = { creating = m }, label = { Text(m.title) }, leadingIcon = { Icon(m.icon, null, Modifier.size(18.dp)) })
                    }
                }
                Text(
                    "Custom voices work with every language model that supports cloning. The star marks the voice Android uses for this model.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                SectionTitle("Your voices")
                if (custom.isEmpty()) Text("None yet — record, import, remix or blend one above.", style = MaterialTheme.typography.bodyMedium)
            } else {
                Text(
                    "This model has no voice encoder, so it can only use its built-in voices. The star marks the voice Android uses.",
                    style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 8.dp),
                )
            }
        }
        items(custom, key = { "c:" + it.id }) { m ->
            val id = "c:" + m.id
            var menu by remember { mutableStateOf(false) }
            ListItem(
                headlineContent = { Text(m.name) },
                supportingContent = { Text(app.voices.voicesFor(b).firstOrNull { it.id == id }?.subtitle ?: "") },
                leadingContent = { StarButton(defaultVoice == id) { app.prefs.setDefaultVoice(b, id) } },
                trailingContent = {
                    Row {
                        PlayButton(playing == id) { play(id) }
                        IconButton(onClick = { menu = true }) { Icon(Icons.Default.MoreVert, "More options for ${m.name}") }
                        DropdownMenu(menu, { menu = false }) {
                            DropdownMenuItem(text = { Text("Rename") }, leadingIcon = { Icon(Icons.Default.Edit, null) }, onClick = { menu = false; renaming = m.id to m.name })
                            DropdownMenuItem(text = { Text("Share reference clip") }, leadingIcon = { Icon(Icons.Default.Share, null) }, onClick = {
                                menu = false
                                val dir = File(ctx.cacheDir, "exports").apply { mkdirs() }
                                val f = File(dir, "${m.name.replace(Regex("[^A-Za-z0-9_-]"), "_")}.wav")
                                app.voices.referenceFile(m.id).copyTo(f, overwrite = true)
                                val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.files", f)
                                ctx.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("audio/wav").putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), "Share"))
                            })
                            DropdownMenuItem(text = { Text("Delete") }, leadingIcon = { Icon(Icons.Default.Delete, null) }, onClick = { menu = false; deleting = m.id })
                        }
                    }
                },
            )
            HorizontalDivider()
        }
        item { SectionTitle("Built-in voices (${spec.title})") }
        items(spec.voices, key = { "b:" + it.key }) { v ->
            val id = "b:" + v.key
            val have = remember(rev, b) { app.voices.hasBuiltin(b, v.key) }
            ListItem(
                headlineContent = { Text(v.label) },
                supportingContent = { Text(v.gender + if (have) "" else " · not downloaded") },
                leadingContent = { if (have) StarButton(defaultVoice == id) { app.prefs.setDefaultVoice(b, id) } else Icon(Icons.Default.CloudDownload, null) },
                trailingContent = {
                    when {
                        busyKey == id -> CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
                        have -> Row {
                            PlayButton(playing == id) { play(id) }
                            IconButton(onClick = { app.engines.forgetVoice(id); app.voices.deleteBuiltin(b, v.key) }) { Icon(Icons.Default.Delete, "Remove ${v.label}") }
                        }
                        else -> TextButton(onClick = {
                            busyKey = id
                            scope.launch {
                                try { withContext(Dispatchers.IO) { app.voices.downloadBuiltin(b, v.key) } } catch (e: Throwable) { message = "Download failed: ${e.message}" }
                                busyKey = null
                            }
                        }) { Text("Get") }
                    }
                },
            )
        }
    }

    creating?.let { mode -> CreateVoiceDialog(app, b, mode) { creating = null } }

    renaming?.let { (id, name) ->
        var text by remember { mutableStateOf(name) }
        AlertDialog(
            onDismissRequest = { renaming = null },
            title = { Text("Rename voice") },
            text = { OutlinedTextField(text, { text = it }, singleLine = true, label = { Text("Name") }) },
            confirmButton = { TextButton(onClick = { app.voices.rename(id, text); renaming = null }) { Text("Save") } },
            dismissButton = { TextButton(onClick = { renaming = null }) { Text("Cancel") } },
        )
    }
    deleting?.let { id ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text("Delete ${app.voices.displayName("c:$id")}?") },
            text = { Text("The reference recording and its embeddings are removed from this phone. This cannot be undone.") },
            confirmButton = { TextButton(onClick = { app.engines.forgetVoice("c:$id"); app.voices.deleteCustom(id); deleting = null }) { Text("Delete") } },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun PlayButton(playing: Boolean, onClick: () -> Unit) {
    IconButton(onClick = onClick) {
        if (playing) Icon(Icons.Default.Stop, "Stop preview") else Icon(Icons.Default.PlayArrow, "Play preview")
    }
}

@Composable
private fun StarButton(isDefault: Boolean, onClick: () -> Unit) {
    IconButton(onClick = onClick) {
        if (isDefault) Icon(Icons.Default.Star, "Default voice", tint = MaterialTheme.colorScheme.primary)
        else Icon(Icons.Default.StarBorder, "Make default voice")
    }
}

@Suppress("unused")
@Composable
private fun Spacer8() = androidx.compose.foundation.layout.Spacer(Modifier.fillMaxWidth().padding(4.dp))
