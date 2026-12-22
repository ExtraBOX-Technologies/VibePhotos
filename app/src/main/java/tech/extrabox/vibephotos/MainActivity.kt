package tech.extrabox.vibephotos

import android.content.ContentResolver
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.core.content.IntentCompat
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import tech.extrabox.vibephotos.edit.EditModel
import tech.extrabox.vibephotos.edit.EditVideoModel
import tech.extrabox.vibephotos.nearby.Payload
import tech.extrabox.vibephotos.ui.AppRoot
import tech.extrabox.vibephotos.ui.AppViewModel
import tech.extrabox.vibephotos.ui.EditorScreen
import tech.extrabox.vibephotos.ui.SendSheet
import tech.extrabox.vibephotos.ui.VideoEditorScreen
import tech.extrabox.vibephotos.ui.SingleViewer
import tech.extrabox.vibephotos.ui.Tab
import tech.extrabox.vibephotos.ui.VibeTheme

class MainActivity : ComponentActivity() {
    private val model: AppViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) handle(intent)
        setContent { VibeTheme { AppRoot(model) } }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handle(intent)
    }

    override fun onStart() {
        super.onStart()
        // Access may have been changed in system settings while we were away.
        app.library.refresh()
        app.nearby.recheck()
    }

    private fun handle(intent: Intent) {
        if (intent.action == ACTION_NEARBY) model.show(Tab.Nearby)
    }

    companion object {
        const val ACTION_NEARBY = "tech.extrabox.vibephotos.NEARBY"
    }
}

/** Shows one photo or video that another app asked to see. */
class ViewActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        val uri = intent.data
        if (uri == null) {
            finish()
            return
        }
        val type = intent.type ?: contentResolver.getType(uri) ?: "image/*"
        setContent { VibeTheme(dark = true) { SingleViewer(uri, type, onClose = ::finish) } }
    }
}

/** Edits one picture, from the gallery or from another app such as the system's screenshot button. */
class EditActivity : ComponentActivity() {
    private val model: EditModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(SystemBarStyle.dark(Color.TRANSPARENT), SystemBarStyle.dark(Color.TRANSPARENT))
        super.onCreate(savedInstanceState)
        val uri = toEdit() ?: return finish()
        // Reading starts before anything is drawn, so the picture is there sooner.
        model.open(uri, fromGallery = intent.getBooleanExtra(FROM_GALLERY, false))
        setContent { VibeTheme(dark = true) { EditorScreen(model, onClose = ::finish) } }
    }

    companion object {
        /** Set by our own screens, where what is edited is already part of the user's photos. */
        const val FROM_GALLERY = "tech.extrabox.vibephotos.FROM_GALLERY"
    }
}

/** Turns or trims one video, from the gallery or from another app. */
class EditVideoActivity : ComponentActivity() {
    private val model: EditVideoModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(SystemBarStyle.dark(Color.TRANSPARENT), SystemBarStyle.dark(Color.TRANSPARENT))
        super.onCreate(savedInstanceState)
        val uri = toEdit() ?: return finish()
        model.open(uri)
        setContent { VibeTheme(dark = true) { VideoEditorScreen(model, onClose = ::finish) } }
    }
}

/** Refuses paths into our own private files, which another app could hand us. */
private fun ComponentActivity.toEdit(): Uri? = intent.data?.takeIf {
    it.scheme == ContentResolver.SCHEME_CONTENT && it.authority?.startsWith(packageName) != true
}

/** The send sheet on its own, over whichever app the user is sharing from. */
class ShareActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        val uris = sharedUris(intent)
        val text = intent.getStringExtra(Intent.EXTRA_TEXT)
        lifecycleScope.launch {
            val payload = when {
                uris.isNotEmpty() -> withContext(Dispatchers.IO) { app.nearby.outgoing.describe(uris) }
                    .takeIf { it.isNotEmpty() }
                    ?.let { Payload.Files(it, app.settings.settings.value.keepDetails) }
                !text.isNullOrBlank() -> Payload.Text(text)
                else -> null
            }
            if (payload == null) {
                android.widget.Toast.makeText(
                    this@ShareActivity,
                    "Nothing here that can be sent",
                    android.widget.Toast.LENGTH_LONG,
                ).show()
                finish()
            } else {
                setContent { VibeTheme { SendSheet(payload, onClose = ::finish) } }
            }
        }
    }

    private fun sharedUris(intent: Intent): List<Uri> {
        return if (intent.action == Intent.ACTION_SEND_MULTIPLE) {
            IntentCompat.getParcelableArrayListExtra(intent, Intent.EXTRA_STREAM, Uri::class.java).orEmpty()
        } else {
            listOfNotNull(IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java))
        }
    }
}
