package tech.extrabox.vibephotos.ui

import android.content.Context
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Redo
import androidx.compose.material.icons.automirrored.rounded.Undo
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.WifiTethering
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import tech.extrabox.vibephotos.app
import tech.extrabox.vibephotos.data.LibraryRepository
import tech.extrabox.vibephotos.edit.Edited
import tech.extrabox.vibephotos.edit.History
import tech.extrabox.vibephotos.nearby.Outgoing
import tech.extrabox.vibephotos.nearby.Payload

/** Across the top of both editors. */
@Composable
internal fun EditorBar(
    history: History<*>,
    ready: Boolean,
    savable: Boolean,
    onClose: () -> Unit,
    onUndo: () -> Unit,
    onRedo: () -> Unit,
    onSave: () -> Unit,
    onShare: () -> Unit,
    onNearby: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().topBarInsets().padding(horizontal = 4.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClose) { Icon(Icons.Rounded.Close, "Close") }
        IconButton(onUndo, enabled = history.canUndo) { Icon(Icons.AutoMirrored.Rounded.Undo, "Undo") }
        IconButton(onRedo, enabled = history.canRedo) { Icon(Icons.AutoMirrored.Rounded.Redo, "Redo") }
        Spacer(Modifier.weight(1f))
        TextButton(onSave, enabled = ready && savable) { Text("Save") }
        IconButton(onShare, enabled = ready) { Icon(Icons.Rounded.Share, "Share with other apps") }
        Button(onNearby, Modifier.padding(horizontal = 6.dp), enabled = ready) {
            Icon(Icons.Rounded.WifiTethering, null, Modifier.size(18.dp))
            Text("Nearby", Modifier.padding(start = 6.dp))
        }
    }
}

@Composable
internal fun LeaveDialog(copies: Boolean, onStay: () -> Unit, onDiscard: () -> Unit, onSave: () -> Unit) {
    AlertDialog(
        onDismissRequest = onStay,
        title = { Text("Save your changes?") },
        text = if (copies) ({ Text("They go into a copy. The original stays as it is.") }) else null,
        confirmButton = { TextButton(onSave) { Text(if (copies) "Save copy" else "Save") } },
        dismissButton = { TextButton(onDiscard) { Text("Discard") } },
    )
}

/** Asks about a screenshot that was only just taken, which is deleted unless it is saved. */
@Composable
internal fun ScreenshotDialog(onStay: () -> Unit, onDiscard: () -> Unit, onSave: () -> Unit) {
    AlertDialog(
        onDismissRequest = onStay,
        title = { Text("Save this screenshot?") },
        text = {
            Text(
                if (LibraryRepository.HAS_TRASH) {
                    "If you discard it, it is deleted. You can still get it back from Recently deleted for 30 days."
                } else {
                    "If you discard it, it is deleted. This cannot be undone."
                },
            )
        },
        confirmButton = { TextButton(onSave) { Text("Save") } },
        dismissButton = { TextButton(onDiscard) { Text("Discard") } },
    )
}

@Composable
internal fun ProblemDialog(problem: String, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        text = { Text(problem) },
        confirmButton = { TextButton(onDismiss) { Text("OK") } },
    )
}

@Composable
internal fun ToolButton(
    icon: ImageVector,
    label: String,
    chosen: Boolean,
    modifier: Modifier,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    val color = when {
        !enabled -> MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
        chosen -> MaterialTheme.colorScheme.primary
        else -> MaterialTheme.colorScheme.onSurface
    }
    Column(
        modifier
            .clip(RoundedCornerShape(16.dp))
            .background(if (chosen) MaterialTheme.colorScheme.surfaceContainerHigh else Color.Transparent)
            .clickable(enabled, role = Role.Button, onClick = onClick)
            .semantics { selected = chosen }
            .padding(vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        Icon(icon, null, tint = color)
        Text(label, style = MaterialTheme.typography.labelSmall, color = color, maxLines = 1, softWrap = false)
    }
}

/** With nothing edited, the original itself is passed on. */
internal suspend fun unchanged(context: Context, uri: Uri): Payload = Payload.Files(
    withContext(Dispatchers.IO) { context.app.nearby.outgoing.describe(listOf(uri)) },
    context.app.settings.settings.value.keepDetails,
)

internal fun Edited.outgoing(link: Uri) = Outgoing(link, file.name, mimeType, file.length())

internal fun Edited.payload(context: Context, link: Uri): Payload =
    Payload.Files(listOf(outgoing(link)), context.app.settings.settings.value.keepDetails)
