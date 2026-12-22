package tech.extrabox.vibephotos.edit

import android.app.Application
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class Tool(val label: String) {
    Crop("Crop"),
    Pen("Draw"),
    Marker("Marker"),
    Arrow("Arrow"),
    Frame("Box"),
    Text("Text"),
    Cover("Hide"),
}

/** One picture being edited. Lives through rotation of the phone. */
class EditModel(app: Application) : AndroidViewModel(app) {
    private val files = EditedFiles(app)
    private val pictures = Pictures(app.contentResolver, files)

    var picture by mutableStateOf<Picture?>(null)
        private set

    /** A screenshot that came straight from taking it. It only stays on the phone if the user saves it. */
    var isNewScreenshot by mutableStateOf(false)
        private set
    var problem by mutableStateOf<String?>(null)
    var busy by mutableStateOf(false)
        private set

    var history by mutableStateOf(History(Edits()))
        private set

    /** The change under the finger, which becomes a step when it lifts. */
    var draft by mutableStateOf<Edits?>(null)
    val shown: Edits get() = draft ?: history.current

    var tool by mutableStateOf(Tool.Pen)
        private set
    var color by mutableStateOf(COLORS.first())
    var size by mutableStateOf(1)
    var zoom by mutableFloatStateOf(1f)
    var pan by mutableStateOf(Offset.Zero)

    /** What has already been saved, so leaving need not ask about it. Sending it is not saving it. */
    private var kept by mutableStateOf(Edits())
    val unsaved: Boolean get() = history.current != kept
    val changed: Boolean get() = history.current != Edits()
    val onlyTurned: Boolean get() = history.current.onlyTurned

    /** The last result, as sending right after sharing should not have to draw it all again. */
    private var rendered: Pair<Edits, Edited>? = null
    private var opened: Uri? = null

    fun open(uri: Uri, fromGallery: Boolean) {
        if (opened == uri) return
        opened = uri
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val new = !fromGallery && files.isNewScreenshot(uri)
                val found = pictures.open(uri)
                withContext(Dispatchers.Main) {
                    isNewScreenshot = new
                    picture = found
                }
            } catch (_: IOException) {
                problem = "This picture cannot be opened."
            } catch (_: SecurityException) {
                problem = "The other app did not allow this picture to be opened."
            }
            files.clearOld()
        }
    }

    fun choose(next: Tool) {
        // The crop is easier to place with the whole picture in view.
        if (next == Tool.Crop) resetView()
        tool = next
    }

    fun resetView() {
        zoom = 1f
        pan = Offset.Zero
    }

    fun commit(next: Edits) {
        draft = null
        history = history.then(next)
    }

    fun undo() {
        draft = null
        history = history.undone()
    }

    fun redo() {
        draft = null
        history = history.redone()
    }

    fun turn() {
        resetView()
        commit(history.current.turned())
    }

    /** Draws the result and hands it to [then], unless that fails. */
    fun finish(then: suspend (Edited, Uri) -> Unit) = working { picture, edits ->
        val edited = result(picture, edits)
        then(edited, files.link(edited.file))
    }

    /** Turns the original itself, or saves a copy if it is not a kind that can be. Then says whether it was turned. */
    fun replace(then: (Boolean) -> Unit) = working { picture, edits ->
        val done = withContext(Dispatchers.IO) {
            pictures.turn(picture, edits).also {
                if (!it) pictures.render(picture, edits).let { copy -> files.save(picture.uri, copy.file, copy.mimeType) }
            }
        }
        kept = edits
        then(done)
    }

    private suspend fun result(picture: Picture, edits: Edits): Edited {
        val edited = withContext(Dispatchers.IO) {
            rendered?.takeIf { it.first == edits && it.second.file.exists() }?.second ?: pictures.render(picture, edits)
        }
        rendered = edits to edited
        return edited
    }

    private fun working(block: suspend (Picture, Edits) -> Unit) {
        val picture = picture ?: return
        if (busy) return
        busy = true
        val edits = history.current
        viewModelScope.launch {
            try {
                block(picture, edits)
            } catch (_: IOException) {
                problem = "The picture could not be written. The phone may be full."
            } catch (_: SecurityException) {
                problem = "The original can no longer be read. Open it again from the gallery."
            } catch (_: OutOfMemoryError) {
                problem = "This picture is too large for this phone to edit."
            } finally {
                busy = false
            }
        }
    }

    fun save(then: () -> Unit) = working { picture, edits ->
        val edited = result(picture, edits)
        withContext(Dispatchers.IO) { files.save(picture.uri, edited.file, edited.mimeType) }
        kept = edits
        then()
    }

    companion object {
        val COLORS = listOf(0xFFFF3B30, 0xFFFFCC00, 0xFF34C759, 0xFF0A84FF, 0xFFFFFFFF, 0xFF000000).map { it.toInt() }
    }
}
