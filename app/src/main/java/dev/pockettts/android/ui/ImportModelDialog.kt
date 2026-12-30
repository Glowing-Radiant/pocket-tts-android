package dev.pockettts.android.ui

import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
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
import dev.pockettts.android.data.BundleSpec
import dev.pockettts.android.data.Catalog
import dev.pockettts.android.data.ModelFile
import dev.pockettts.android.data.ModelImporter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

private sealed interface ModelStep {
    data object Reading : ModelStep
    class Confirm(val pending: ModelImporter.Pending) : ModelStep
    data object Adding : ModelStep
    class Finished(val title: String, val text: String) : ModelStep
}

/** Opens a file that may hold voices or a model. [expectModel] decides when it is neither, so the message fits. */
@Composable
fun ImportDialog(app: PocketApp, uri: Uri, expectModel: Boolean, onDismiss: () -> Unit) {
    var isModel by remember(uri) { mutableStateOf<Boolean?>(null) }
    LaunchedEffect(uri) {
        isModel = withContext(Dispatchers.IO) {
            runCatching { app.contentResolver.openInputStream(uri)?.use { ModelFile.looksLikeModel(it) } }.getOrNull() ?: expectModel
        }
    }
    when (isModel) {
        true -> ImportModelDialog(app, uri, onDismiss)
        false -> ImportVoicesDialog(app, uri, onDismiss)
        null -> {}
    }
}

/** Reads and tries the model at [uri], asks for its name and language, and adds it. */
@Composable
private fun ImportModelDialog(app: PocketApp, uri: Uri, onDismiss: () -> Unit) {
    val scope = rememberCoroutineScope()
    var step by remember(uri) { mutableStateOf<ModelStep>(ModelStep.Reading) }
    var progress by remember(uri) { mutableStateOf<Float?>(null) }
    var name by remember(uri) { mutableStateOf("") }
    var language by remember(uri) { mutableStateOf("") }
    var languageError by remember(uri) { mutableStateOf(false) }
    val stopped = remember(uri) { AtomicBoolean() }

    fun failed(e: Throwable) = ModelStep.Finished(
        "Could not import", (e as? ModelFile.InvalidFile)?.message ?: "The file could not be read. ${e.message.orEmpty()}".trim(),
    )

    LaunchedEffect(uri) {
        try {
            // Not cancellable, so the unpacked copy is always either shown or cleaned up. [stopped] ends it early.
            val pending = withContext(Dispatchers.IO + NonCancellable) {
                val size = runCatching { app.contentResolver.openAssetFileDescriptor(uri, "r")?.use { it.length } }.getOrNull() ?: -1L
                val input = app.contentResolver.openInputStream(uri) ?: error("It is no longer available.")
                val p = app.modelImporter.open(input) { read ->
                    if (stopped.get()) throw CancellationException("stopped")
                    if (size > 0) progress = (read.toFloat() / size).coerceIn(0f, 1f)
                }
                if (stopped.get()) { p.close(); null } else p
            } ?: return@LaunchedEffect
            name = pending.name
            language = pending.languages
            step = ModelStep.Confirm(pending)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            step = failed(e)
        }
    }
    // Closed, or the phone was turned: do not leave hundreds of megabytes behind.
    DisposableEffect(uri) {
        onDispose {
            stopped.set(true)
            (step as? ModelStep.Confirm)?.pending?.close()
        }
    }

    fun add(pending: ModelImporter.Pending) {
        val locales = app.modelImporter.languages(language)
        languageError = locales == null
        if (locales == null) return
        step = ModelStep.Adding
        scope.launch {
            step = try {
                val (spec, hasVoice) = withContext(Dispatchers.IO + NonCancellable) {
                    val spec = app.modelImporter.finish(pending, name, locales)
                    // One without voices of its own starts with a recording from Kyutai's library, if there is a connection.
                    if (!app.voices.hasBuiltin(spec.id, spec.defaultVoice)) runCatching { app.voices.downloadBuiltin(spec.id, spec.defaultVoice) }
                    spec to (app.engines.resolveVoice(spec.id, null) != null)
                }
                ModelStep.Finished("Imported", summary(app, spec, hasVoice))
            } catch (e: Exception) {
                failed(e)
            }
        }
    }

    fun close() { if (step != ModelStep.Adding) onDismiss() }

    val s = step
    AlertDialog(
        // A tap beside the dialog must not throw away a long import.
        onDismissRequest = { if (s is ModelStep.Finished) close() },
        title = {
            Text(
                when (s) {
                    ModelStep.Reading, ModelStep.Adding -> "Importing a model"
                    is ModelStep.Confirm -> "Import this model?"
                    is ModelStep.Finished -> s.title
                },
                Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            )
        },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                when (s) {
                    ModelStep.Reading -> {
                        Text("Reading the file and checking that the model can speak. This can take a minute.")
                        progress?.let { p -> LinearProgressIndicator(progress = { p }, modifier = Modifier.fillMaxWidth()) }
                            ?: LinearProgressIndicator(Modifier.fillMaxWidth())
                    }
                    ModelStep.Adding -> Text("Adding…")
                    is ModelStep.Confirm -> {
                        Text("The model works. It takes ${formatMb(s.pending.bytes)}, and has " + when (s.pending.voiceCount) {
                            0 -> "no voices of its own. It can use your own voices and recordings from Kyutai's library."
                            1 -> "one voice."
                            else -> "${s.pending.voiceCount} voices."
                        })
                        if (s.pending.badVoices.isNotEmpty()) Text("Some voices in the file cannot be used: ${s.pending.badVoices.joinToString()}.")
                        if (s.pending.credit.isNotBlank()) Text(s.pending.credit)
                        OutlinedTextField(name, { name = it }, label = { Text("Name") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                        OutlinedTextField(
                            language, { language = it; languageError = false }, label = { Text("Language") }, singleLine = true, isError = languageError,
                            supportingText = {
                                Text(
                                    if (languageError) "This language is not known. Type its name, such as Czech, or its code, such as cs."
                                    else "If the model speaks several, separate them with commas.",
                                    if (languageError) Modifier.semantics { liveRegion = LiveRegionMode.Polite } else Modifier,
                                )
                            },
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Text("Only import models from people you trust.")
                    }
                    is ModelStep.Finished -> Text(s.text)
                }
            }
        },
        confirmButton = {
            when (s) {
                is ModelStep.Confirm -> TextButton(onClick = { add(s.pending) }) { Text("Import") }
                is ModelStep.Finished -> TextButton(onClick = ::close) { Text("OK") }
                else -> {}
            }
        },
        dismissButton = if (s is ModelStep.Confirm || s == ModelStep.Reading) ({ TextButton(onClick = ::close) { Text("Cancel") } }) else null,
    )
}

/** Says for which languages Android speaks with the new model right away. */
private fun summary(app: PocketApp, spec: BundleSpec, hasVoice: Boolean): String {
    val (now, later) = spec.locales.partition { l ->
        Catalog.preferred(app.models.installed().filter { it.localeFor(l.language) != null }, app.prefs.bundleForLanguage(l.language), l.language)?.id == spec.id
    }
    fun names(of: List<Locale>) = of.joinToString(" and ") { it.getDisplayLanguage(Locale.ENGLISH) }
    return listOfNotNull(
        "${spec.title} is now in the Models tab.",
        if (now.isEmpty()) null else "Android uses it for ${names(now)}.",
        if (later.isEmpty()) null else "For ${names(later)}, Android keeps the model it uses now. You can change that in the Models tab.",
        if (hasVoice) null else "It has no voice yet, because none could be downloaded. Get one in the Voices tab.",
    ).joinToString(" ")
}
