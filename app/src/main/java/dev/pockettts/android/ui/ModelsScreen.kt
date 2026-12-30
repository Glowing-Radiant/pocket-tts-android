package dev.pockettts.android.ui

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.pockettts.android.PocketApp
import dev.pockettts.android.data.BundleSpec
import dev.pockettts.android.data.BundleStatus
import dev.pockettts.android.data.Catalog
import java.util.Locale

@Composable
private fun Progress(st: BundleStatus.Downloading, onPause: () -> Unit) {
    LinearProgressIndicator(progress = { st.fraction }, modifier = Modifier.fillMaxWidth())
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
            "${formatMb(st.done)} of ${formatMb(st.total)} · ${st.file}",
            style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite },
        )
        TextButton(onClick = onPause) { Text("Pause") }
    }
}

@Composable
fun ModelsScreen(app: PocketApp, openModelFile: (Uri) -> Unit) {
    val status by app.models.status.collectAsState()
    val updates by app.models.updates.collectAsState()
    val prefsRev by app.prefs.changes.collectAsState()
    val pickFile = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> uri?.let(openModelFile) }
    var confirmDelete by remember { mutableStateOf<BundleSpec?>(null) }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(
            "Models are downloaded once from Hugging Face and then run offline. Kyutai's models cover English and six European " +
                "languages; community models built on Pocket TTS add Polish, six Indian languages, Basque and Indonesian.",
            style = MaterialTheme.typography.bodyMedium,
        )
        // Zips come under several types, and some file managers do not know theirs.
        OutlinedButton(onClick = { pickFile.launch(arrayOf("*/*")) }) { Text("Import a model from a file") }
        val (imported, listed) = Catalog.bundles.partition { it.imported }
        (listOf("imported" to imported).filter { imported.isNotEmpty() } +
            listed.groupBy { if (it.alsoSpeaks.isEmpty()) it.locale.language else it.id }.toList()).forEach { (_, specs) ->
            SectionTitle(specs.first().let { s -> if (s.imported) "Imported models" else if (s.alsoSpeaks.isEmpty()) s.locale.getDisplayLanguage(s.locale).replaceFirstChar { it.uppercase() } else s.title })
            specs.forEach { spec ->
                val st = status[spec.id] ?: BundleStatus.NotInstalled
                SectionCard {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(spec.title, style = MaterialTheme.typography.titleMedium)
                            Text("${spec.note} ${spec.layers} layers · ~${spec.approxMb} MB", style = MaterialTheme.typography.bodySmall)
                            if (spec.credit.isNotBlank()) Text(spec.credit, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                    // Which model Android uses, for each language that more than one installed model speaks.
                    if (st == BundleStatus.Installed) for (locale in spec.locales) {
                        val lang = locale.language
                        val rivals = Catalog.bundles.filter { status[it.id] == BundleStatus.Installed && it.localeFor(lang) != null }
                        if (rivals.size < 2) continue
                        val chosen = remember(prefsRev, rivals) { Catalog.preferred(rivals, app.prefs.bundleForLanguage(lang), lang)?.id }
                        Row(
                            Modifier.fillMaxWidth().selectable(chosen == spec.id, role = Role.RadioButton) {
                                app.prefs.setBundleForLanguage(lang, spec.id); app.engines.release()
                            }.padding(vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(selected = chosen == spec.id, onClick = null)
                            Text("Android uses this for ${locale.getDisplayLanguage(Locale.ENGLISH)}", Modifier.padding(start = 12.dp))
                        }
                    }
                    updates[spec.id]?.let { update ->
                        Text("A better version is available (~${spec.approxMb} MB). It misreads fewer words, and its built-in voices no longer cut off. This one keeps speaking until the new one is ready.")
                        when (update) {
                            is BundleStatus.Downloading -> Progress(update) { app.models.cancel(spec.id) }
                            is BundleStatus.Failed -> {
                                Text("Update failed: ${update.message}", color = MaterialTheme.colorScheme.error)
                                Button(onClick = { app.models.update(spec.id) }) { Text("Resume update") }
                            }
                            else -> Button(onClick = { app.models.update(spec.id) }) { Text("Update") }
                        }
                    }
                    when (st) {
                        BundleStatus.NotInstalled -> Button(onClick = { app.models.download(spec.id) }) { Text("Download") }
                        is BundleStatus.Downloading -> Progress(st) { app.models.cancel(spec.id) }
                        BundleStatus.Installed -> Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("Installed · ${formatMb(app.models.sizeOnDisk(spec.id))}", modifier = Modifier.weight(1f), color = MaterialTheme.colorScheme.primary)
                            OutlinedButton(onClick = { confirmDelete = spec }) { Text("Delete") }
                        }
                        is BundleStatus.Failed -> {
                            Text("Download failed: ${st.message}", color = MaterialTheme.colorScheme.error)
                            Button(onClick = { app.models.download(spec.id) }) { Text("Resume") }
                        }
                    }
                }
            }
        }
    }
    confirmDelete?.let { spec ->
        AlertDialog(
            onDismissRequest = { confirmDelete = null },
            title = { Text("Delete ${spec.title}?") },
            text = { Text("Frees ${formatMb(app.models.sizeOnDisk(spec.id))}. Your custom voices are kept." +
                if (spec.imported) " Voices that came with this model are deleted too. To get it back, you need the file you imported." else "") },
            confirmButton = {
                TextButton(onClick = {
                    app.engines.release(spec.id)
                    app.models.delete(spec.id); confirmDelete = null
                }) { Text("Delete") }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = null }) { Text("Cancel") } },
        )
    }
}
