package dev.pockettts.android.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.AudioFile
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.FileOpen
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.StarBorder
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.pockettts.android.data.BundleSpec
import dev.pockettts.android.data.SystemVoices
import dev.pockettts.android.data.VoiceRow

/** The line under a voice's name, most telling part first. */
private fun describe(r: VoiceRow, showLanguage: Boolean): String = listOfNotNull(
    r.about,
    if (showLanguage && !r.mine && r.defaultFor.isEmpty()) SystemVoices.modelLabel(r.models.single()) else null,
    if (r.defaultFor.isNotEmpty()) "Used for ${r.defaultFor.joinToString { SystemVoices.modelLabel(it) }}" else null,
    if (!r.onPhone) "Not downloaded" else null,
).joinToString(" · ")

@Composable
fun VoiceListItem(
    r: VoiceRow, showLanguage: Boolean, playing: Boolean, downloading: Boolean,
    onOpen: () -> Unit, onPlay: () -> Unit, onDownload: () -> Unit, onMakeDefault: (BundleSpec) -> Unit,
) {
    ListItem(
        headlineContent = { Text(r.name, maxLines = 2, overflow = TextOverflow.Ellipsis) },
        supportingContent = { Text(describe(r, showLanguage), maxLines = 2, overflow = TextOverflow.Ellipsis) },
        leadingContent = { Avatar(r) },
        trailingContent = {
            when {
                downloading -> CircularProgressIndicator(Modifier.size(24.dp).semantics { contentDescription = "Downloading ${r.name}" }, strokeWidth = 2.dp)
                !r.onPhone -> IconButton(onClick = onDownload) { Icon(Icons.Default.Download, "Download ${r.name}") }
                r.models.isNotEmpty() -> IconButton(onClick = onPlay) {
                    if (playing) Icon(Icons.Default.Stop, "Stop ${r.name}") else Icon(Icons.Default.PlayArrow, "Play ${r.name}")
                }
            }
        },
        modifier = Modifier.clickable(onClickLabel = "open options", role = Role.Button, onClick = onOpen).semantics {
            // The common actions without leaving the row, from a screen reader's actions menu.
            customActions = buildList {
                if (!r.onPhone) add(CustomAccessibilityAction("Download") { onDownload(); true })
                else {
                    if (r.models.isNotEmpty()) add(CustomAccessibilityAction(if (playing) "Stop" else "Play") { onPlay(); true })
                    (r.models - r.defaultFor.toSet()).forEach { m ->
                        add(CustomAccessibilityAction("Use for ${SystemVoices.modelLabel(m)}") { onMakeDefault(m); true })
                    }
                }
            }
        },
    )
}

/** Initial of the voice, or a star when Android uses it. Decoration: the text next to it says the same. */
@Composable
fun Avatar(r: VoiceRow) {
    val colors = MaterialTheme.colorScheme
    val (back, front) = when {
        r.defaultFor.isNotEmpty() -> colors.primary to colors.onPrimary
        r.mine -> colors.tertiaryContainer to colors.onTertiaryContainer
        r.onPhone -> colors.secondaryContainer to colors.onSecondaryContainer
        else -> colors.surfaceContainerHighest to colors.onSurfaceVariant
    }
    Box(Modifier.size(40.dp).clip(CircleShape).background(back).clearAndSetSemantics {}, contentAlignment = Alignment.Center) {
        if (r.defaultFor.isNotEmpty()) Icon(Icons.Default.Star, null, tint = front)
        else Text(r.name.firstOrNull()?.uppercase() ?: "", color = front, style = MaterialTheme.typography.titleMedium)
    }
}

/** A quiet "Label: value" button that opens a pick-one menu. */
@Composable
fun <T> MenuButton(
    label: String, options: List<T>, selected: T, optionLabel: (T) -> String, onSelect: (T) -> Unit,
    extra: String? = null, onExtra: () -> Unit = {},
) {
    var open by remember { mutableStateOf(false) }
    Box {
        TextButton(onClick = { open = true }) {
            Text("$label: ${optionLabel(selected)}")
            Icon(Icons.Default.ArrowDropDown, null)
        }
        DropdownMenu(open, { open = false }) {
            options.forEach { o ->
                DropdownMenuItem(
                    text = { Text(optionLabel(o)) }, onClick = { open = false; onSelect(o) },
                    trailingIcon = if (o == selected) ({ Icon(Icons.Default.Check, null) }) else null,
                    modifier = Modifier.semantics { this.selected = o == selected },
                )
            }
            if (extra != null) {
                HorizontalDivider()
                DropdownMenuItem(text = { Text(extra) }, onClick = { open = false; onExtra() })
            }
        }
    }
}

/** Everything that can be done with one voice. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun VoiceSheet(
    r: VoiceRow, playing: Boolean, downloading: Boolean, onDismiss: () -> Unit,
    onPlay: () -> Unit, onDownload: () -> Unit, onMakeDefault: (BundleSpec) -> Unit,
    onRename: () -> Unit, onExport: () -> Unit, onShare: () -> Unit, onShareClip: () -> Unit, onDelete: () -> Unit,
) = Sheet(r.name, describe(r, showLanguage = true), onDismiss) {
    if (!r.onPhone) {
        if (downloading) SheetText("Downloading…") else SheetItem(Icons.Default.Download, "Download", onClick = onDownload)
        return@Sheet
    }
    if (r.models.isEmpty()) SheetText("None of your language models can use this voice. Download one that supports cloning, such as English.")
    else SheetItem(if (playing) Icons.Default.Stop else Icons.Default.PlayArrow, if (playing) "Stop" else "Play a sample", onClick = onPlay)
    r.models.forEach { m ->
        val language = SystemVoices.modelLabel(m)
        if (m in r.defaultFor) SheetItem(Icons.Default.Star, "Used for $language", "Android and screen readers speak with this voice")
        else SheetItem(Icons.Default.StarBorder, "Use for $language", onClick = { onMakeDefault(m) })
    }
    if (r.mine) {
        SheetItem(Icons.Default.Edit, "Rename", onClick = onRename)
        SheetItem(Icons.Default.Save, "Export to a file", onClick = onExport)
        SheetItem(Icons.Default.Share, "Share voice", onClick = onShare)
        SheetItem(Icons.Default.AudioFile, "Share reference clip", onClick = onShareClip)
        SheetItem(Icons.Default.Delete, "Delete", color = MaterialTheme.colorScheme.error, onClick = onDelete)
    } else if (r.models.single().let { it.imported && it.voice(r.voiceId.removePrefix("b:"))?.url == null }) {
        SheetText("This voice came with an imported model, and is deleted together with it.")
    } else {
        SheetItem(Icons.Default.Delete, "Remove from this phone", "You can download it again", onClick = onDelete)
    }
}

/** The ways to get a voice of one's own. */
@Composable
fun NewVoiceSheet(canCreate: Boolean, onDismiss: () -> Unit, onCreate: (CreateMode) -> Unit, onImport: () -> Unit, onModels: () -> Unit) =
    Sheet("New voice", "Works in every language whose model supports cloning.", onDismiss) {
        if (canCreate) CreateMode.entries.forEach { m -> SheetItem(m.icon, m.title, m.blurb, onClick = { onCreate(m) }) }
        else SheetItem(Icons.Default.Download, "Get a language model", "Making a voice needs one that supports cloning, such as English", onClick = onModels)
        SheetItem(Icons.Default.FileOpen, "Import a voice file", "Voices exported from Pocket TTS", onClick = onImport)
    }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun Sheet(title: String, about: String, onDismiss: () -> Unit, content: @Composable () -> Unit) {
    // No drag handle: a screen reader would land on it instead of on the title.
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), dragHandle = null) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(top = 24.dp, bottom = 16.dp)) {
            Text(title, style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(horizontal = 16.dp).semantics { heading() })
            Text(
                about, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 8.dp),
            )
            content()
        }
    }
}

@Composable
fun SheetText(text: String) = Text(text, Modifier.padding(horizontal = 16.dp, vertical = 12.dp))

/** One action of a sheet; without [onClick] it only states something. */
@Composable
fun SheetItem(icon: ImageVector, title: String, about: String? = null, color: Color = Color.Unspecified, onClick: (() -> Unit)? = null) {
    ListItem(
        headlineContent = { Text(title, color = color) },
        supportingContent = about?.let { { Text(it) } },
        leadingContent = { Icon(icon, null, tint = if (color != Color.Unspecified) color else MaterialTheme.colorScheme.onSurfaceVariant) },
        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
        modifier = if (onClick != null) Modifier.clickable(role = Role.Button, onClick = onClick) else Modifier.semantics(mergeDescendants = true) {},
    )
}
