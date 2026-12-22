package tech.extrabox.vibephotos.ui

import android.content.ActivityNotFoundException
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import tech.extrabox.vibephotos.app
import tech.extrabox.vibephotos.data.commonType
import tech.extrabox.vibephotos.data.shareToApps
import tech.extrabox.vibephotos.nearby.Outgoing

/** Hands files to other apps, without their details unless the user wants those to go along. */
class Sharing internal constructor(val uris: (List<Uri>) -> Unit, val files: (List<Outgoing>) -> Unit)

@Composable
fun rememberSharing(): Sharing {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val outgoing = context.app.nearby.outgoing
    var work by remember { mutableStateOf<Job?>(null) }
    var question by remember { mutableStateOf<Pair<List<Outgoing>, List<Outgoing>>?>(null) }

    fun attempt(block: suspend () -> Unit) {
        if (work != null) return
        work = scope.launch {
            try {
                block()
            } catch (_: ActivityNotFoundException) {
                Toast.makeText(context, "No app on this phone takes this.", Toast.LENGTH_LONG).show()
            } catch (_: SecurityException) {
                Toast.makeText(context, "The app this came from does not allow sharing it.", Toast.LENGTH_LONG).show()
            } catch (_: IOException) {
                Toast.makeText(context, "Nothing was shared. A file could not be read, or the phone is full.", Toast.LENGTH_LONG).show()
            } finally {
                work = null
            }
        }
    }

    suspend fun hand(files: List<Outgoing>, asTheyAre: Set<Uri>) {
        if (files.isEmpty()) return
        val keep = context.app.settings.settings.value.keepDetails
        val links = withContext(Dispatchers.IO) { outgoing.links(files, keep, asTheyAre) }
        shareToApps(context, links, commonType(files.map { it.mimeType }))
    }

    suspend fun start(files: List<Outgoing>) {
        val keep = context.app.settings.settings.value.keepDetails
        val stuck = if (keep) emptyList() else withContext(Dispatchers.IO) { outgoing.examine(files).stuck }
        if (stuck.isEmpty()) hand(files, emptySet()) else question = files to stuck
    }

    question?.let { (files, stuck) ->
        StuckDialog(files, stuck, onDismiss = { question = null }) { chosen, asTheyAre ->
            question = null
            attempt { hand(chosen, asTheyAre) }
        }
    }
    work?.let { job ->
        var slow by remember(job) { mutableStateOf(false) }
        LaunchedEffect(job) {
            delay(500)
            slow = true
        }
        if (slow) {
            AlertDialog(
                onDismissRequest = {},
                text = {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(18.dp)) {
                        CircularProgressIndicator(Modifier.size(28.dp))
                        Text("Getting ready to share")
                    }
                },
                confirmButton = { TextButton({ job.cancel() }) { Text("Cancel") } },
            )
        }
    }
    return Sharing(
        uris = { uris -> attempt { start(withContext(Dispatchers.IO) { outgoing.describe(uris) }) } },
        files = { files -> attempt { start(files) } },
    )
}

/** Asks about files whose details cannot be removed. Answers with what to send, and which of it goes as it is. */
@Composable
internal fun StuckDialog(
    all: List<Outgoing>,
    stuck: List<Outgoing>,
    onDismiss: () -> Unit,
    onAnswer: (List<Outgoing>, Set<Uri>) -> Unit,
) {
    val only = stuck.size == all.size
    val problem = if (stuck.size == 1) {
        "VibePhotos can't remove the details from ${stuck[0].name}. They may say where it was taken and with which camera."
    } else {
        "VibePhotos can't remove the details from ${stuck.size} files. They may say where they were taken and with which camera."
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Details can't be removed") },
        text = { Text(problem) },
        confirmButton = {
            TextButton({ onAnswer(all, stuck.map { it.uri }.toSet()) }) { Text("Send anyway") }
        },
        dismissButton = {
            if (only) {
                TextButton(onDismiss) { Text("Don't send") }
            } else {
                TextButton({ onAnswer(all - stuck.toSet(), emptySet()) }) { Text("Leave out") }
            }
        },
    )
}
