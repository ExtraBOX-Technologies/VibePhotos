package tech.extrabox.vibephotos.ui

import android.app.Application
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import tech.extrabox.vibephotos.app
import tech.extrabox.vibephotos.data.MediaItem
import tech.extrabox.vibephotos.data.Source
import tech.extrabox.vibephotos.nearby.Payload

enum class Tab(val label: String) { Library("Library"), Albums("Albums"), Nearby("Nearby") }

sealed interface Screen {
    data class Album(val source: Source) : Screen

    data class Viewer(val source: Source, val startId: Long) : Screen

    data object Search : Screen

    data object Settings : Screen
}

/** What is about to be shared, for the send sheet. */
sealed interface ToSend {
    data class Uris(val uris: List<Uri>) : ToSend

    data class Text(val text: String) : ToSend
}

/** Where the user is. Survives rotation; the data itself lives in the app's stores. */
class AppViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application.app
    val library = app.library.library
    val albums = app.store.albums
    val settings = app.settings.settings

    var tab by mutableStateOf(Tab.Library)
    val stack = mutableStateListOf<Screen>()

    var selecting by mutableStateOf(false)
        private set
    var selection by mutableStateOf(emptySet<Long>())
        private set
    var toSend by mutableStateOf<ToSend?>(null)
    var searchText by mutableStateOf("")

    /** What was just deleted without asking, for as long as that can be undone. */
    var removed by mutableStateOf<List<MediaItem>?>(null)

    /** What the open viewer should go back to, once it is there again. */
    var restored by mutableStateOf<Long?>(null)

    fun open(screen: Screen) {
        if (screen !is Screen.Viewer) stopSelecting()
        stack += screen
    }

    fun back() {
        if (stack.isNotEmpty()) stack.removeAt(stack.lastIndex)
    }

    fun show(tab: Tab) {
        stopSelecting()
        stack.clear()
        this.tab = tab
    }

    fun startSelecting() {
        selecting = true
    }

    fun stopSelecting() {
        selecting = false
        selection = emptySet()
    }

    fun select(ids: Set<Long>) {
        selecting = true
        selection = ids
    }

    fun toggle(id: Long) {
        selection = if (id in selection) selection - id else selection + id
    }

    fun sendText(text: String): Payload = Payload.Text(text)
}
