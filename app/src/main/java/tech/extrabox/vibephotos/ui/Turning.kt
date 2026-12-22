package tech.extrabox.vibephotos.ui

import android.app.Activity
import android.app.RecoverableSecurityException
import android.content.Context
import android.content.IntentSender
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import tech.extrabox.vibephotos.app

/**
 * Saves a photo or video that was only turned: over the original or as a copy, whichever the user
 * prefers. Asks the first time, and until the answer is to be remembered.
 */
@Composable
internal fun rememberTurnSaving(
    original: Uri?,
    /** Whether this kind of file can be. If not, there is no need for Android to ask about changing it. */
    replaceable: Boolean,
    onReplace: () -> Unit,
    onCopy: () -> Unit,
): () -> Unit {
    val settings = LocalContext.current.app.settings
    val change = rememberChangeRequest()
    var asking by remember { mutableStateOf(false) }

    fun go(replace: Boolean) {
        when {
            !replace || original == null -> onCopy()
            !replaceable -> onReplace()
            // Some apps let us see a photo of theirs, but not change it.
            else -> change(original) { allowed -> if (allowed) onReplace() else onCopy() }
        }
    }

    if (asking) {
        var replace by remember { mutableStateOf(settings.settings.value.replaceTurned) }
        var always by remember { mutableStateOf(true) }
        AlertDialog(
            onDismissRequest = { asking = false },
            title = { Text("Replace the original?") },
            text = {
                Column {
                    Choice("Replace the original", replace) { replace = true }
                    Choice("Save as a new copy", !replace) { replace = false }
                    Row(
                        Modifier.padding(top = 8.dp).fillMaxWidth().toggleable(always, role = Role.Checkbox) { always = it },
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Checkbox(always, null, Modifier.padding(12.dp))
                        Text("Always do this. You can change it in the settings.")
                    }
                }
            },
            confirmButton = {
                TextButton({
                    asking = false
                    if (always) settings.update { it.copy(replaceTurned = replace, askTurned = false) }
                    go(replace)
                }) { Text("Save") }
            },
            dismissButton = { TextButton({ asking = false }) { Text("Cancel") } },
        )
    }
    return {
        val now = settings.settings.value
        if (now.askTurned) asking = true else go(now.replaceTurned)
    }
}

@Composable
private fun Choice(label: String, chosen: Boolean, onChoose: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().selectable(chosen, role = Role.RadioButton, onClick = onChoose),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(chosen, null, Modifier.padding(12.dp))
        Text(label)
    }
}

/**
 * Makes sure that a file may be changed, which Android may have to ask about. Answers false if there
 * is no way. There is no answer if the user says no.
 */
@Composable
internal fun rememberChangeRequest(): (Uri, (Boolean) -> Unit) -> Unit {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var whenAllowed by remember { mutableStateOf<(Boolean) -> Unit>({}) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) {
        if (it.resultCode == Activity.RESULT_OK) whenAllowed(true)
    }
    return { uri, onAnswer ->
        scope.launch {
            when (val access = withContext(Dispatchers.IO) { access(context, uri) }) {
                Access.Allowed -> onAnswer(true)
                Access.Refused -> onAnswer(false)
                is Access.Ask -> {
                    whenAllowed = onAnswer
                    launcher.launch(IntentSenderRequest.Builder(access.request).build())
                }
            }
        }
    }
}

private sealed interface Access {
    data object Allowed : Access

    data object Refused : Access

    class Ask(val request: IntentSender) : Access
}

private fun access(context: Context, uri: Uri): Access = try {
    val file = context.contentResolver.openFileDescriptor(uri, "rw")
    file?.close()
    if (file != null) Access.Allowed else Access.Refused
} catch (e: SecurityException) {
    when {
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && uri.authority?.substringAfter('@') == MediaStore.AUTHORITY -> try {
            Access.Ask(MediaStore.createWriteRequest(context.contentResolver, listOf(uri)).intentSender)
        } catch (_: IllegalArgumentException) {
            Access.Refused
        }
        e is RecoverableSecurityException -> Access.Ask(e.userAction.actionIntent.intentSender)
        else -> Access.Refused
    }
} catch (_: IOException) {
    Access.Refused
} catch (_: IllegalArgumentException) {
    Access.Refused
} catch (_: UnsupportedOperationException) {
    Access.Refused
}
