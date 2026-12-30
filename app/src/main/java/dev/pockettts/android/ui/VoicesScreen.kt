package dev.pockettts.android.ui

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Blender
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.FileOpen
import androidx.compose.material.icons.filled.LibraryMusic
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import dev.pockettts.android.PocketApp
import dev.pockettts.android.data.BundleSpec
import dev.pockettts.android.data.Catalog
import dev.pockettts.android.data.SpeakText.fileName
import dev.pockettts.android.data.SystemVoices
import dev.pockettts.android.data.VoiceFile
import dev.pockettts.android.data.VoiceFilter
import dev.pockettts.android.data.VoiceList
import dev.pockettts.android.data.VoiceRow
import dev.pockettts.android.data.VoiceSort
import dev.pockettts.core.PocketTtsEngine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.time.LocalDate

enum class CreateMode(val title: String, val icon: ImageVector, val blurb: String) {
    RECORD("Record", Icons.Default.Mic, "Clone from 5–15 s of your microphone"),
    IMPORT("From audio file", Icons.Default.FileOpen, "Clone from an audio file"),
    LIBRARY("Kyutai library", Icons.Default.LibraryMusic, "Editable copy of a built-in voice"),
    REMIX("Remix", Icons.Default.Tune, "Shift pitch & character of a voice"),
    BLEND("Blend", Icons.Default.Blender, "Mix two voices together"),
}

/**
 * All voices of the installed models in one list. A row has the voice's name, one line about it
 * and a play or download button; everything else is in the sheet that opens from the row, so a
 * screen reader passes two stops per voice.
 */
@Composable
fun VoicesScreen(app: PocketApp, openModels: () -> Unit, openVoiceFile: (Uri) -> Unit) {
    val statusMap by app.models.status.collectAsState()
    val rev by app.voices.revision.collectAsState()
    val prefsRev by app.prefs.changes.collectAsState()
    val installed = remember(statusMap) { app.models.installed() }
    val scope = rememberCoroutineScope()
    val ctx = LocalContext.current
    val snackbar = remember { SnackbarHostState() }

    var rows by remember { mutableStateOf<List<VoiceRow>?>(null) }
    LaunchedEffect(installed, rev, prefsRev) {
        rows = withContext(Dispatchers.IO) { VoiceList.load(installed, app.voices) { app.engines.resolveVoice(it, null) } }
    }

    var filter by rememberSaveable { mutableStateOf(VoiceFilter.ALL) }
    var sort by rememberSaveable { mutableStateOf(VoiceSort.RECOMMENDED) }
    var model by rememberSaveable { mutableStateOf<String?>(null) }
    if (model != null && installed.none { it.id == model }) model = null
    var query by rememberSaveable { mutableStateOf<String?>(null) } // null: the search field is closed

    var playing by remember { mutableStateOf<String?>(null) }
    var token by remember { mutableStateOf<PocketTtsEngine.CancelToken?>(null) }
    val downloading = remember { mutableStateListOf<String>() }
    var openRow by rememberSaveable { mutableStateOf<String?>(null) }
    var choosingNew by rememberSaveable { mutableStateOf(false) }
    var creating by remember { mutableStateOf<CreateMode?>(null) }
    var renaming by remember { mutableStateOf<VoiceRow?>(null) }
    var deleting by remember { mutableStateOf<VoiceRow?>(null) }

    DisposableEffect(Unit) { onDispose { token?.cancel() } }

    fun say(text: String) {
        scope.launch {
            snackbar.currentSnackbarData?.dismiss()
            snackbar.showSnackbar(text, duration = SnackbarDuration.Long)
        }
    }

    /** The model a voice is heard with here: the chosen language, else one it is the default for. */
    fun modelFor(r: VoiceRow): BundleSpec? = r.models.firstOrNull { it.id == model } ?: r.defaultFor.firstOrNull()
        ?: r.models.firstOrNull { it.id == app.prefs.playgroundBundle } ?: r.models.firstOrNull()

    fun play(r: VoiceRow) {
        token?.cancel()
        if (playing == r.key) { playing = null; return }
        val spec = modelFor(r) ?: return
        val t = app.engines.newJob()
        token = t; playing = r.key
        scope.launch {
            try {
                withContext(Dispatchers.Default) { VoiceLab(app).previewSaved(spec.id, r.voiceId, Catalog.sampleText(spec.id), t) }
            } catch (e: Exception) {
                if (!t.isCancelled) say("Could not play ${r.name}: ${e.message}")
            } finally {
                if (token === t) playing = null
            }
        }
    }

    fun download(r: VoiceRow) {
        if (r.key in downloading) return
        downloading += r.key
        scope.launch {
            try {
                withContext(Dispatchers.IO) { app.voices.downloadBuiltin(r.models.single().id, r.voiceId.removePrefix("b:")) }
                say("${r.name} downloaded.")
            } catch (e: Exception) {
                say("Could not download ${r.name}: ${e.message}")
            } finally {
                downloading -= r.key
            }
        }
    }

    fun makeDefault(r: VoiceRow, spec: BundleSpec) {
        app.prefs.setDefaultVoice(spec.id, r.voiceId)
        say("Android now uses ${r.name} for ${SystemVoices.modelLabel(spec)}.")
    }

    // Voices waiting for the system's "save as" screen, which may outlive this activity.
    var exporting by rememberSaveable { mutableStateOf(emptyList<String>()) }
    val saveFile = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(VoiceFile.MIME)) { uri ->
        val ids = exporting
        exporting = emptyList()
        if (uri != null) scope.launch {
            try {
                withContext(Dispatchers.IO) {
                    app.voices.export(ids, ctx.contentResolver.openOutputStream(uri, "wt") ?: error("the file cannot be written"))
                }
                say(if (ids.size == 1) "Voice saved." else "${ids.size} voices saved.")
            } catch (e: Exception) {
                say("Could not save: ${e.message}")
            }
        }
    }
    val pickFile = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> uri?.let(openVoiceFile) }
    fun importVoices() = pickFile.launch(arrayOf("*/*"))
    fun export(ids: List<String>, name: String) { exporting = ids; saveFile.launch("${fileName(name)}.${VoiceFile.EXTENSION}") }

    fun share(name: String, type: String, write: (File) -> Unit) {
        scope.launch {
            try {
                val f = File(ctx.cacheDir, "exports/${fileName(name)}")
                withContext(Dispatchers.IO) { f.parentFile?.mkdirs(); write(f) }
                val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.files", f)
                ctx.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType(type).putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), "Share"))
            } catch (e: Exception) {
                say("Could not share: ${e.message}")
            }
        }
    }

    val all = rows
    val mine = all.orEmpty().filter { it.mine }

    if (installed.isEmpty() && all != null && mine.isEmpty()) {
        Column(Modifier.padding(16.dp)) {
            SectionCard {
                Text("Voices need a language model. Download one to start.")
                FilledTonalButton(onClick = openModels) { Text("Download a model") }
                TextButton(onClick = ::importVoices) { Text("Import voices from a file") }
            }
        }
        return
    }

    val sections = remember(all, filter, model, sort, query) { VoiceList.arrange(all.orEmpty(), filter, model, sort, query.orEmpty()) }

    Box(Modifier.fillMaxSize()) {
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 80.dp)) {
            item(key = "controls") {
                Controls(
                    installed, filter, { filter = it }, sort, { sort = it }, model, { model = it }, query, { query = it },
                    onNew = { choosingNew = true }, onImport = ::importVoices, onModels = openModels,
                    onExportAll = if (mine.isEmpty()) null else ({
                        export(mine.map { it.voiceId.removePrefix("c:") }, "Pocket TTS voices ${LocalDate.now()}")
                    }),
                )
                if (all != null) {
                    val count = sections.sumOf { it.rows.size }
                    Text(
                        if (count == 1) "1 voice" else "$count voices",
                        style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        // Tells a screen reader what a filter or search did.
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp).semantics { liveRegion = LiveRegionMode.Polite },
                    )
                }
            }
            if (all != null && sections.isEmpty()) item(key = "empty") {
                Column(Modifier.padding(16.dp)) {
                    if (filter == VoiceFilter.MINE && mine.isEmpty()) {
                        Text("You have not made a voice yet. Record one, or start from a voice you like.")
                    } else {
                        Text("No voice matches.")
                        TextButton(onClick = { filter = VoiceFilter.ALL; model = null; query = null }) { Text("Show all voices") }
                    }
                }
            }
            for (section in sections) {
                section.title?.let { t -> item(key = "title/$t") { SectionTitle(t, Modifier.padding(horizontal = 16.dp)) } }
                items(section.rows, key = { it.key }) { r ->
                    VoiceListItem(
                        r, showLanguage = model == null && installed.size > 1 && sort != VoiceSort.LANGUAGE,
                        playing = playing == r.key, downloading = r.key in downloading,
                        onOpen = { openRow = r.key }, onPlay = { play(r) }, onDownload = { download(r) }, onMakeDefault = { makeDefault(r, it) },
                    )
                }
            }
        }
        SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter))
    }

    all?.firstOrNull { it.key == openRow }?.let { r ->
        VoiceSheet(
            r, playing = playing == r.key, downloading = r.key in downloading, onDismiss = { openRow = null },
            onPlay = { play(r) }, onDownload = { download(r) }, onMakeDefault = { makeDefault(r, it) },
            onRename = { openRow = null; renaming = r },
            onExport = { openRow = null; export(listOf(r.voiceId.removePrefix("c:")), r.name) },
            onShare = { openRow = null; share("${r.name}.${VoiceFile.EXTENSION}", VoiceFile.MIME) { f -> app.voices.export(listOf(r.voiceId.removePrefix("c:")), f.outputStream()) } },
            onShareClip = { openRow = null; share("${r.name}.wav", "audio/wav") { f -> app.voices.referenceFile(r.voiceId.removePrefix("c:")).copyTo(f, overwrite = true) } },
            onDelete = {
                openRow = null
                if (r.mine) deleting = r else {
                    app.engines.forgetVoice(r.voiceId); app.voices.deleteBuiltin(r.models.single().id, r.voiceId.removePrefix("b:"))
                    say("${r.name} removed from this phone.")
                }
            },
        )
    }

    // New voices are made with one model but work with all that can clone.
    val cloning = installed.filter { it.canClone }
    val maker = cloning.firstOrNull { it.id == model } ?: cloning.firstOrNull { it.id == app.prefs.playgroundBundle } ?: cloning.firstOrNull()
    if (choosingNew) NewVoiceSheet(
        canCreate = maker != null, onDismiss = { choosingNew = false },
        onCreate = { choosingNew = false; creating = it },
        onImport = { choosingNew = false; importVoices() },
        onModels = { choosingNew = false; openModels() },
    )
    creating?.let { mode -> if (maker != null) CreateVoiceDialog(app, maker.id, mode) { creating = null } }

    renaming?.let { r ->
        var text by remember { mutableStateOf(r.name) }
        AlertDialog(
            onDismissRequest = { renaming = null },
            title = { Text("Rename voice") },
            text = { OutlinedTextField(text, { text = it }, singleLine = true, label = { Text("Name") }) },
            confirmButton = { TextButton(onClick = { app.voices.rename(r.voiceId.removePrefix("c:"), text); renaming = null }, enabled = text.isNotBlank()) { Text("Save") } },
            dismissButton = { TextButton(onClick = { renaming = null }) { Text("Cancel") } },
        )
    }
    deleting?.let { r ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text("Delete ${r.name}?") },
            text = { Text("The recording and everything made from it are removed from this phone. This cannot be undone, unless you exported the voice.") },
            confirmButton = {
                TextButton(onClick = {
                    app.engines.forgetVoice(r.voiceId); app.voices.deleteCustom(r.voiceId.removePrefix("c:")); deleting = null
                    say("${r.name} deleted.")
                }) { Text("Delete") }
            },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun Controls(
    installed: List<BundleSpec>,
    filter: VoiceFilter, onFilter: (VoiceFilter) -> Unit,
    sort: VoiceSort, onSort: (VoiceSort) -> Unit,
    model: String?, onModel: (String?) -> Unit,
    query: String?, onQuery: (String?) -> Unit,
    onNew: () -> Unit, onImport: () -> Unit, onModels: () -> Unit, onExportAll: (() -> Unit)?,
) {
    Column {
        Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            FilledTonalButton(onClick = onNew) {
                Icon(Icons.Default.Add, null, Modifier.size(18.dp)); Spacer(Modifier.size(8.dp)); Text("New voice")
            }
            Spacer(Modifier.weight(1f))
            if (query == null) IconButton(onClick = { onQuery("") }) { Icon(Icons.Default.Search, "Search voices") }
            Box {
                var open by remember { mutableStateOf(false) }
                IconButton(onClick = { open = true }) { Icon(Icons.Default.MoreVert, "Import and export") }
                DropdownMenu(open, { open = false }) {
                    DropdownMenuItem(text = { Text("Import voices") }, leadingIcon = { Icon(Icons.Default.FileOpen, null) }, onClick = { open = false; onImport() })
                    DropdownMenuItem(
                        text = { Text("Export all my voices") }, leadingIcon = { Icon(Icons.Default.Save, null) },
                        enabled = onExportAll != null, onClick = { open = false; onExportAll?.invoke() },
                    )
                }
            }
        }
        if (query != null) {
            val focus = remember { FocusRequester() }
            LaunchedEffect(Unit) { if (query.isEmpty()) focus.requestFocus() }
            BackHandler { onQuery(null) }
            OutlinedTextField(
                query, { onQuery(it) }, singleLine = true, label = { Text("Search voices") }, placeholder = { Text("Name, language, female…") },
                trailingIcon = { IconButton(onClick = { onQuery(null) }) { Icon(Icons.Default.Close, "Close search") } },
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).focusRequester(focus),
            )
        }
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            VoiceFilter.entries.forEach { f -> FilterChip(selected = filter == f, onClick = { onFilter(f) }, label = { Text(f.label) }) }
        }
        FlowRow(Modifier.padding(horizontal = 4.dp)) {
            val languages = listOf<BundleSpec?>(null) + installed
            MenuButton("Language", languages, installed.firstOrNull { it.id == model }, { it?.let(SystemVoices::modelLabel) ?: "All" }, { onModel(it?.id) }, "Get more languages", onModels)
            MenuButton("Sort", VoiceSort.entries, sort, { it.label }, onSort)
        }
    }
}
