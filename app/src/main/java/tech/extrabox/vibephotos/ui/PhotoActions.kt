package tech.extrabox.vibephotos.ui

import android.app.Activity
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.RequiresApi
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import tech.extrabox.vibephotos.app
import tech.extrabox.vibephotos.data.FILES_PER_REQUEST
import tech.extrabox.vibephotos.data.LibraryRepository
import tech.extrabox.vibephotos.data.MediaItem
import tech.extrabox.vibephotos.data.Requests
import tech.extrabox.vibephotos.data.deleteDirectly
import tech.extrabox.vibephotos.data.isMislabelled
import tech.extrabox.vibephotos.data.moveAsNamed
import tech.extrabox.vibephotos.data.notMoved

/** Favourite, delete and restore, going through whatever confirmation this Android asks for. */
class PhotoActions(
    val canFavorite: Boolean,
    val setFavorite: (List<MediaItem>, Boolean, () -> Unit) -> Unit,
    val delete: (List<MediaItem>, () -> Unit) -> Unit,
    val restore: (List<MediaItem>, () -> Unit) -> Unit,
    val deleteForever: (List<MediaItem>, () -> Unit) -> Unit,
)

/** Whether Android asks about every change itself. It stops once the user lets the app manage photos. */
fun androidAsks(context: Context) = LibraryRepository.HAS_TRASH && !mayManage(context)

private fun mayManage(context: Context) =
    Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && MediaStore.canManageMedia(context)

/** Opens the page where the user can let the app manage photos. Android 11 does not have it. */
fun openManageAccess(context: Context) {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
    context.startActivity(Intent(Settings.ACTION_REQUEST_MANAGE_MEDIA, Uri.fromParts("package", context.packageName, null)))
}

private class Question(val items: List<MediaItem>, val forever: Boolean, val done: () -> Unit)

/**
 * Belongs to the whole app rather than to a screen. A screen can be gone by the time Android
 * answers, as when everything on it was deleted.
 */
val LocalPhotoActions = compositionLocalOf<PhotoActions> { error("No actions here") }

@Composable
fun rememberPhotoActions(model: AppViewModel): PhotoActions {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var queue by remember { mutableStateOf<List<PendingIntent>>(emptyList()) }
    var whenDone by remember { mutableStateOf<() -> Unit>({}) }
    var question by remember { mutableStateOf<Question?>(null) }

    lateinit var ask: (List<PendingIntent>) -> Unit
    val launcher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartIntentSenderForResult(),
    ) { result ->
        val rest = queue.drop(1)
        queue = emptyList()
        if (result.resultCode == Activity.RESULT_OK) {
            if (rest.isEmpty()) whenDone() else ask(rest)
        }
    }
    ask = { requests ->
        queue = requests
        launcher.launch(IntentSenderRequest.Builder(requests.first().intentSender).build())
    }

    fun say(text: String) = Toast.makeText(context, text, Toast.LENGTH_LONG).show()

    fun request(items: List<MediaItem>, done: () -> Unit, make: (List<Uri>) -> PendingIntent) {
        if (items.isEmpty() || queue.isNotEmpty()) return
        whenDone = done
        ask(items.map { it.uri }.chunked(FILES_PER_REQUEST).map(make))
    }

    /** Moves [items] to the trash or out of it. Then says which could not be. */
    @RequiresApi(Build.VERSION_CODES.R)
    fun move(items: List<MediaItem>, toTrash: Boolean, done: () -> Unit, then: (List<MediaItem>) -> Unit) {
        if (items.isEmpty() || queue.isNotEmpty()) return
        val (mislabelled, others) = items.partition { it.isMislabelled }
        fun requests(items: List<MediaItem>, make: (List<Uri>) -> PendingIntent) =
            items.map { it.uri }.chunked(FILES_PER_REQUEST).map(make)
        whenDone = {
            done()
            scope.launch {
                moveAsNamed(context, mislabelled, toTrash)
                then(notMoved(context, items, toTrash))
            }
        }
        // Those that only need permission go first. If the user then says no, nothing has happened yet.
        ask(requests(mislabelled) { Requests.change(context, it) } + requests(others) { Requests.trash(context, it, toTrash) })
    }

    /** Deletes without another word, but in a way that can be taken back where that was not asked about. */
    fun carryOut(items: List<MediaItem>, forever: Boolean, asked: Boolean, done: () -> Unit) {
        when {
            LibraryRepository.HAS_TRASH && forever -> request(items, done) { Requests.delete(context, it) }
            LibraryRepository.HAS_TRASH -> move(items, toTrash = true, done) { left ->
                val gone = items - left.toSet()
                if (!asked && gone.isNotEmpty()) model.removed = gone
                if (left.isNotEmpty()) say("${counted(left.size, "item")} could not be deleted")
            }
            asked -> scope.launch {
                deleteDirectly(context, items.map { it.uri })
                done()
            }
            else -> {
                // Without a trash, the only way back is not to have done it yet.
                context.app.library.removeSoon(items, UNDO_MS)
                model.removed = items
                done()
            }
        }
    }

    question?.let { (items, forever, done) ->
        AlertDialog(
            onDismissRequest = { question = null },
            title = { Text("Delete ${counted(items.size, "item")}?") },
            text = {
                Text(
                    when {
                        !LibraryRepository.HAS_TRASH -> "This Android version has no trash, so this cannot be undone."
                        forever -> "This cannot be undone."
                        else -> "You can still get it back from Recently deleted for 30 days."
                    },
                )
            },
            confirmButton = {
                TextButton({
                    question = null
                    carryOut(items, forever, asked = true, done)
                }) { Text("Delete") }
            },
            dismissButton = { TextButton({ question = null }) { Text("Keep") } },
        )
    }

    fun delete(items: List<MediaItem>, forever: Boolean, done: () -> Unit) {
        if (items.isEmpty()) return
        val wanted = forever || context.app.settings.settings.value.askToDelete
        // Once is enough, but not where Android would only ask about changing a file.
        val android = androidAsks(context) && (forever || items.none { it.isMislabelled })
        if (wanted && !android) question = Question(items, forever, done) else carryOut(items, forever, asked = android, done)
    }

    return PhotoActions(
        canFavorite = LibraryRepository.HAS_TRASH,
        setFavorite = { items, on, done ->
            if (LibraryRepository.HAS_TRASH) request(items, done) { Requests.favorite(context, it, on) }
        },
        delete = { items, done -> delete(items, forever = false, done) },
        restore = { items, done ->
            if (LibraryRepository.HAS_TRASH) {
                move(items, toTrash = false, done) { left ->
                    if (left.isNotEmpty()) say("${counted(left.size, "item")} could not be restored")
                }
            }
        },
        deleteForever = { items, done -> delete(items, forever = true, done) },
    )
}

private operator fun Question.component1() = items

private operator fun Question.component2() = forever

private operator fun Question.component3() = done

/** Offers, for a few seconds, to take back a deletion that was not asked about. */
@Composable
fun UndoBar(model: AppViewModel, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val actions = LocalPhotoActions.current
    val removed = model.removed
    // Stays readable while the bar moves away.
    var last by remember { mutableStateOf<List<MediaItem>>(emptyList()) }
    LaunchedEffect(removed) {
        if (removed == null) return@LaunchedEffect
        last = removed
        delay(UNDO_MS)
        model.removed = null
    }
    AnimatedVisibility(
        visible = removed != null,
        modifier = modifier,
        enter = slideInVertically { it } + fadeIn(),
        exit = slideOutVertically { it } + fadeOut(),
    ) {
        Surface(
            shape = CircleShape,
            color = MaterialTheme.colorScheme.inverseSurface,
            shadowElevation = 8.dp,
        ) {
            val items = removed ?: last
            Row(Modifier.padding(start = 22.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                val what = when {
                    items.size != 1 -> "${items.size} items"
                    items[0].isVideo -> "Video"
                    else -> "Photo"
                }
                Text("$what deleted", Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                TextButton({
                    model.removed = null
                    if (model.stack.lastOrNull() is Screen.Viewer) model.restored = items.first().id
                    if (LibraryRepository.HAS_TRASH) actions.restore(items) {} else context.app.library.keep(items)
                }) { Text("Undo", color = MaterialTheme.colorScheme.inversePrimary) }
            }
        }
    }
}

/** The switch for asking before deleting, with what Android has to say about it. */
@Composable
fun AskToDeleteSetting() {
    val context = LocalContext.current
    val app = context.app
    val settings by app.settings.settings.collectAsStateWithLifecycle()
    val android = rememberOnResume { androidAsks(context) }
    val flip = {
        val ask = !settings.askToDelete
        app.settings.update { it.copy(askToDelete = ask) }
        if (!ask && android) openManageAccess(context)
    }
    ListRow(
        "Ask before deleting",
        detail = when {
            settings.askToDelete -> "Off, photos are deleted at once, with a few seconds to undo it."
            android && Build.VERSION.SDK_INT < Build.VERSION_CODES.S -> "Android 11 still asks each time, and has no way to turn that off."
            android -> "Android still asks each time. Tap below to let VibePhotos manage photos without that."
            else -> "Photos are deleted at once, with a few seconds to undo it."
        },
        onClick = flip,
    ) { androidx.compose.material3.Switch(settings.askToDelete, { flip() }) }
    if (!settings.askToDelete && android && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        ListRow("Allow in Android's settings", detail = "Turn on VibePhotos there.", onClick = { openManageAccess(context) })
    }
}

private const val UNDO_MS = 6_000L
