package dev.pockettts.android.ui

import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.pockettts.android.PocketApp
import dev.pockettts.android.data.VoiceFile
import dev.pockettts.android.data.VoiceStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private sealed interface ImportStep {
    data object Reading : ImportStep
    class Confirm(val pending: VoiceStore.PendingImport) : ImportStep
    data object Adding : ImportStep
    class Finished(val title: String, val text: String) : ImportStep
}

/** Reads the voice file at [uri], shows what is in it, and adds the voices once confirmed. */
@Composable
fun ImportVoicesDialog(app: PocketApp, uri: Uri, onDismiss: () -> Unit) {
    val scope = rememberCoroutineScope()
    var step by remember(uri) { mutableStateOf<ImportStep>(ImportStep.Reading) }

    fun failed(e: Throwable) = ImportStep.Finished(
        "Could not import", (e as? VoiceFile.InvalidFile)?.message ?: "The file could not be read. ${e.message.orEmpty()}".trim(),
    )

    LaunchedEffect(uri) {
        step = try {
            // Not cancellable, so the unpacked copy always reaches a step that cleans it up.
            val pending = withContext(Dispatchers.IO + NonCancellable) {
                val input = app.contentResolver.openInputStream(uri) ?: error("It is no longer available.")
                app.voices.openImport(input)
            }
            if (pending.names.isEmpty()) {
                pending.close()
                ImportStep.Finished("Nothing to import", "You already have ${pending.alreadyHere.joinToString()}.")
            } else ImportStep.Confirm(pending)
        } catch (e: Exception) {
            failed(e)
        }
    }

    fun close() {
        if (step == ImportStep.Adding) return
        (step as? ImportStep.Confirm)?.pending?.close()
        onDismiss()
    }

    val s = step
    AlertDialog(
        onDismissRequest = ::close,
        title = {
            Text(
                when (s) {
                    ImportStep.Reading, ImportStep.Adding -> "Importing voices"
                    is ImportStep.Confirm -> if (s.pending.names.size == 1) "Import ${s.pending.names.single()}?" else "Import ${s.pending.names.size} voices?"
                    is ImportStep.Finished -> s.title
                },
                Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                when (s) {
                    ImportStep.Reading -> Text("Reading the file…")
                    ImportStep.Adding -> Text("Adding…")
                    is ImportStep.Confirm -> {
                        if (s.pending.names.size > 1) Text(s.pending.names.joinToString())
                        if (s.pending.alreadyHere.isNotEmpty()) Text("Already on this phone: ${s.pending.alreadyHere.joinToString()}.")
                        Text("Only import a voice if it is yours or you have the speaker's permission.")
                    }
                    is ImportStep.Finished -> Text(s.text)
                }
            }
        },
        confirmButton = {
            when (s) {
                is ImportStep.Confirm -> TextButton(onClick = {
                    step = ImportStep.Adding
                    scope.launch {
                        step = try {
                            val names = withContext(Dispatchers.IO + NonCancellable) { app.voices.finishImport(s.pending) }
                            ImportStep.Finished("Imported", "${names.joinToString()} ${if (names.size == 1) "is" else "are"} now in Your voices.")
                        } catch (e: Exception) {
                            failed(e)
                        }
                    }
                }) { Text("Import") }
                is ImportStep.Finished -> TextButton(onClick = ::close) { Text("OK") }
                else -> {}
            }
        },
        dismissButton = if (s is ImportStep.Confirm) ({ TextButton(onClick = ::close) { Text("Cancel") } }) else null,
    )
}
