package dev.pockettts.android.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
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
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.pockettts.android.PocketApp
import dev.pockettts.android.data.BundleSpec
import dev.pockettts.android.data.BundleStatus
import dev.pockettts.android.data.Catalog

@Composable
fun ModelsScreen(app: PocketApp) {
    val status by app.models.status.collectAsState()
    val prefsRev by app.prefs.changes.collectAsState()
    var confirmDelete by remember { mutableStateOf<BundleSpec?>(null) }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(
            "Models are downloaded once from Hugging Face and then run offline. Kyutai's models cover English and five European " +
                "languages; community models built on Pocket TTS add Dutch, Hindi, Tamil, Telugu, Basque and Indonesian.",
            style = MaterialTheme.typography.bodyMedium,
        )
        Catalog.bundles.groupBy { it.locale.language }.forEach { (lang, specs) ->
            SectionTitle(specs.first().locale.getDisplayLanguage(specs.first().locale).replaceFirstChar { it.uppercase() })
            val installedHere = specs.filter { status[it.id] == BundleStatus.Installed }
            specs.forEach { spec ->
                val st = status[spec.id] ?: BundleStatus.NotInstalled
                SectionCard {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(spec.title, style = MaterialTheme.typography.titleMedium)
                            Text("${spec.note} ${spec.layers} layers · ~${spec.approxMb} MB", style = MaterialTheme.typography.bodySmall)
                            Text(spec.credit, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        if (installedHere.size > 1 && st == BundleStatus.Installed) {
                            val chosen = remember(prefsRev) { app.prefs.bundleForLanguage(lang) ?: installedHere.minBy { it.layers }.id }
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                RadioButton(selected = chosen == spec.id, onClick = { app.prefs.setBundleForLanguage(lang, spec.id); app.engines.release() })
                                Text("System", style = MaterialTheme.typography.labelSmall)
                            }
                        }
                    }
                    when (st) {
                        BundleStatus.NotInstalled -> Button(onClick = { app.models.download(spec.id) }) { Text("Download") }
                        is BundleStatus.Downloading -> {
                            LinearProgressIndicator(progress = { st.fraction }, modifier = Modifier.fillMaxWidth())
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    "${formatMb(st.done)} of ${formatMb(st.total)} · ${st.file}",
                                    style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite },
                                )
                                TextButton(onClick = { app.models.cancel(spec.id) }) { Text("Pause") }
                            }
                        }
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
            text = { Text("Frees ${formatMb(app.models.sizeOnDisk(spec.id))}. Your custom voices are kept.") },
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
