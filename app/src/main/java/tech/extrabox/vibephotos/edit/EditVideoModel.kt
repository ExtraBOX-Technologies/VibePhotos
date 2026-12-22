package tech.extrabox.vibephotos.edit

import android.app.Application
import android.graphics.Bitmap
import android.net.Uri
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** One video being edited. Lives through rotation of the phone. */
class EditVideoModel(app: Application) : AndroidViewModel(app) {
    private val files = EditedFiles(app)
    private val videos = Videos(app, files)

    var video by mutableStateOf<Video?>(null)
        private set
    var problem by mutableStateOf<String?>(null)

    /** Small pictures along the strip. Null where the phone could not read one. */
    val frames = mutableStateListOf<Bitmap?>()

    var history by mutableStateOf(History(Clip(0, 0)))
        private set

    /** The change under the finger, which becomes a step when it lifts. */
    var draft by mutableStateOf<Clip?>(null)
    val shown: Clip get() = draft ?: history.current

    /** Where playing is, or will go on from. */
    var position by mutableLongStateOf(0L)

    /** How much is written, from 0 to 1, while that is going on. */
    var progress by mutableStateOf<Float?>(null)
        private set

    private var whole = Clip(0, 0)
    /** What has already been saved, so leaving need not ask about it. Sending it is not saving it. */
    private var kept by mutableStateOf(Clip(0, 0))
    val changed: Boolean get() = history.current != whole
    val onlyTurned: Boolean get() = history.current.onlyTurned(whole.end)
    val unsaved: Boolean get() = history.current != kept

    /** The last result, as sending right after sharing should not have to make it all again. */
    private var written: Pair<Clip, Edited>? = null
    private var work: Job? = null
    private var opened: Uri? = null

    fun open(uri: Uri) {
        if (opened == uri) return
        opened = uri
        viewModelScope.launch {
            try {
                val found = withContext(Dispatchers.IO) { videos.open(uri) }
                whole = Clip(0, found.length)
                kept = whole
                history = History(whole)
                video = found
                withContext(Dispatchers.IO) {
                    videos.frames(found, FRAMES, FRAME_HEIGHT) { frame -> viewModelScope.launch { frames += frame } }
                }
            } catch (_: IOException) {
                // Without the small pictures, everything else still works.
                if (video == null) problem = "This video cannot be opened."
            } catch (_: SecurityException) {
                problem = "The other app did not allow this video to be opened."
            }
            withContext(Dispatchers.IO) { files.clearOld() }
        }
    }

    fun commit(next: Clip) {
        draft = null
        history = history.then(next)
        position = position.coerceIn(next.start, next.end)
    }

    fun undo() = go(history.undone())

    fun redo() = go(history.redone())

    private fun go(next: History<Clip>) {
        draft = null
        history = next
        position = position.coerceIn(next.current.start, next.current.end)
    }

    fun turn() = commit(history.current.turned())

    fun reset() = commit(whole)

    /** Writes the result and hands it to [then], unless that fails or is stopped. */
    fun finish(then: suspend (Edited, Uri) -> Unit) = working { video, clip ->
        val edited = result(video, clip)
        then(edited, files.link(edited.file))
    }

    /** Turns the original itself, or saves a copy if it is not a kind that can be. Then says whether it was turned. */
    fun replace(then: (Boolean) -> Unit) = working { video, clip ->
        val done = withContext(Dispatchers.IO) { videos.turn(video, clip) }
        if (!done) {
            val copy = result(video, clip)
            withContext(Dispatchers.IO) { files.save(video.uri, copy.file, copy.mimeType) }
        }
        kept = clip
        then(done)
    }

    private suspend fun result(video: Video, clip: Clip): Edited {
        val edited = written?.takeIf { it.first == clip && it.second.file.exists() }?.second
            ?: videos.export(video, clip) { progress = it }
        written = clip to edited
        return edited
    }

    private fun working(block: suspend (Video, Clip) -> Unit) {
        val video = video ?: return
        if (progress != null) return
        val clip = history.current
        progress = 0f
        work = viewModelScope.launch {
            try {
                block(video, clip)
            } catch (e: IOException) {
                Log.w("VibePhotos", "Could not write a video", e)
                problem = "The video could not be written. The phone may be full, or unable to edit this kind of video."
            } catch (_: SecurityException) {
                problem = "The original can no longer be read. Open it again from the gallery."
            } finally {
                progress = null
            }
        }
    }

    fun stop() {
        work?.cancel()
    }

    fun save(then: () -> Unit) = working { video, clip ->
        val edited = result(video, clip)
        withContext(Dispatchers.IO) { files.save(video.uri, edited.file, edited.mimeType) }
        kept = clip
        then()
    }

    companion object {
        const val FRAMES = 9
        private const val FRAME_HEIGHT = 144
    }
}
