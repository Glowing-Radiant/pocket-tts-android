package dev.pockettts.android.ui

import android.content.Context
import android.content.Intent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withLink
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.FileProvider
import dev.pockettts.android.PocketApp
import dev.pockettts.android.data.ReleaseText
import dev.pockettts.android.data.Updater
import dev.pockettts.android.data.Updater.Phase
import java.io.File

/** What is new in the version that was found, and the button that downloads and installs it. */
@Composable
fun UpdateDialog(app: PocketApp, onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    val state by app.updater.state.collectAsState()
    val version = state.update?.version ?: return
    var problem by remember { mutableStateOf<String?>(null) }
    // Once by itself; if the user then declines, the button is there to try again.
    var installerShown by rememberSaveable { mutableStateOf(state.phase == Phase.READY) }

    fun install(apk: File) { problem = runCatching { openInstaller(ctx, apk) }.exceptionOrNull()?.let { "Android could not open the installer. ${it.message.orEmpty()}" } }

    LaunchedEffect(state.apk) {
        val apk = state.apk ?: return@LaunchedEffect
        if (!installerShown) { installerShown = true; install(apk) }
    }
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize()) {
            UpdateContent(
                state.copy(error = problem ?: state.error), app.updater.installed,
                onClose = onDismiss,
                onUpdate = { state.apk?.takeIf { it.exists() }?.let { install(it) } ?: run { installerShown = false; app.updater.download() } },
                onCancel = { app.updater.cancelDownload() },
                onSkip = { app.prefs.skippedUpdate = version; onDismiss() },
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun UpdateContent(state: Updater.State, installed: String, onClose: () -> Unit, onUpdate: () -> Unit, onCancel: () -> Unit, onSkip: () -> Unit) {
    val update = state.update ?: return
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Update to ${update.version}", Modifier.semantics { heading() }) },
                navigationIcon = { IconButton(onClick = onClose) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Not now") } },
            )
        },
        bottomBar = {
            Surface(tonalElevation = 3.dp) {
                Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    state.error?.let { Text(it, Modifier.semantics { liveRegion = LiveRegionMode.Polite }, color = MaterialTheme.colorScheme.error) }
                    if (state.phase == Phase.DOWNLOADING) {
                        Text("Downloading…", Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                        LinearProgressIndicator(progress = { (state.downloaded.toFloat() / update.apkBytes).coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth())
                        TextButton(onClick = onCancel) { Text("Cancel") }
                    } else {
                        Text(
                            if (state.phase == Phase.READY) "Downloaded. Android asks before it installs, and speech pauses for a few seconds meanwhile."
                            else "You have $installed. Your models, voices and settings stay.",
                            style = MaterialTheme.typography.bodySmall,
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(onClick = onUpdate) { Text(if (state.phase == Phase.READY) "Install" else "Update (${formatMb(update.apkBytes)})") }
                            TextButton(onClick = onSkip) { Text("Skip this version") }
                        }
                    }
                }
            }
        },
    ) { pad ->
        Column(Modifier.padding(pad).fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            for (notes in update.notes) {
                if (update.notes.size > 1) Text("Version ${notes.version}", Modifier.padding(top = 8.dp).semantics { heading() }, style = MaterialTheme.typography.headlineSmall)
                val blocks = remember(notes) { ReleaseText.parse(notes.text) }
                if (blocks.isEmpty()) Text("This release has no notes.")
                blocks.forEach { ReleaseBlock(it) }
            }
        }
    }
}

@Composable
private fun ReleaseBlock(block: ReleaseText.Block) {
    val text = styled(block.spans)
    when (block.kind) {
        ReleaseText.Kind.HEADING -> Text(
            text, Modifier.padding(top = 8.dp).semantics { heading() },
            style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary,
        )
        ReleaseText.Kind.BULLET -> Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("•", Modifier.clearAndSetSemantics {})
            Text(text)
        }
        ReleaseText.Kind.PARAGRAPH -> Text(text)
    }
}

@Composable
private fun styled(spans: List<ReleaseText.Span>): AnnotatedString {
    val link = TextLinkStyles(SpanStyle(color = MaterialTheme.colorScheme.primary, textDecoration = TextDecoration.Underline))
    return buildAnnotatedString {
        for (s in spans) {
            val style = SpanStyle(
                fontWeight = if (s.bold) FontWeight.Bold else null,
                fontStyle = if (s.italic) FontStyle.Italic else null,
                fontFamily = if (s.code) FontFamily.Monospace else null,
            )
            withStyle(style) { if (s.url != null) withLink(LinkAnnotation.Url(s.url, link)) { append(s.text) } else append(s.text) }
        }
    }
}

/** Android's installer also asks to allow installing from this app, the first time. */
private fun openInstaller(ctx: Context, apk: File) = ctx.startActivity(
    Intent(Intent.ACTION_VIEW)
        .setDataAndType(FileProvider.getUriForFile(ctx, "${ctx.packageName}.files", apk), "application/vnd.android.package-archive")
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK),
)
