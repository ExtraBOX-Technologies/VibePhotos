package tech.extrabox.vibephotos.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CollectionsBookmark
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material.icons.rounded.WifiTethering
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import tech.extrabox.vibephotos.app
import tech.extrabox.vibephotos.nearby.Payload

enum class PhotoAccess { None, Some, All }

fun photoAccess(context: android.content.Context): PhotoAccess {
    fun has(permission: String) =
        context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED
    return when {
        Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ->
            if (has(Manifest.permission.READ_EXTERNAL_STORAGE)) PhotoAccess.All else PhotoAccess.None
        has(Manifest.permission.READ_MEDIA_IMAGES) || has(Manifest.permission.READ_MEDIA_VIDEO) ->
            PhotoAccess.All
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE &&
            has(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED) -> PhotoAccess.Some
        else -> PhotoAccess.None
    }
}

fun photoPermissions(): Array<String> = buildList {
    when {
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU -> {
            add(Manifest.permission.READ_MEDIA_IMAGES)
            add(Manifest.permission.READ_MEDIA_VIDEO)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                add(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)
            }
        }
        else -> {
            add(Manifest.permission.READ_EXTERNAL_STORAGE)
            if (Build.VERSION.SDK_INT == Build.VERSION_CODES.Q) {
                add(Manifest.permission.WRITE_EXTERNAL_STORAGE)
            }
        }
    }
    add(Manifest.permission.ACCESS_MEDIA_LOCATION)
}.toTypedArray()

@Composable
fun AppRoot(model: AppViewModel) {
    val context = LocalContext.current
    var access by remember { mutableStateOf(photoAccess(context)) }
    LifecycleResumeEffect(Unit) {
        access = photoAccess(context)
        onPauseOrDispose { }
    }
    val launcher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) {
        access = photoAccess(context)
        context.app.library.refresh()
    }

    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        if (access == PhotoAccess.None) {
            Welcome { launcher.launch(photoPermissions()) }
        } else {
            CompositionLocalProvider(LocalPhotoActions provides rememberPhotoActions(model)) {
                Main(model, access) { launcher.launch(photoPermissions()) }
            }
        }
    }
    IncomingSheet(onShowReceived = { source -> model.show(Tab.Library); model.open(Screen.Album(source)) })
}

@Composable
private fun Welcome(onAllow: () -> Unit) {
    val context = LocalContext.current
    var asked by rememberSaveable { mutableStateOf(false) }
    Column(
        Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).padding(32.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        ListeningSun(active = true, Modifier.size(180.dp))
        Text(
            "Your photos, and an easy way to pass them on",
            Modifier.padding(top = 24.dp),
            style = MaterialTheme.typography.displaySmall,
            textAlign = TextAlign.Center,
        )
        Text(
            "VibePhotos shows what is on this phone and sends it to devices around you with " +
                "LocalSend. Nothing is uploaded: files only travel over your own network.",
            Modifier.padding(top = 16.dp, bottom = 32.dp).widthIn(max = 420.dp),
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        Button({
            asked = true
            onAllow()
        }) { Text("Show my photos") }
        if (asked) {
            TextButton({
                context.startActivity(
                    Intent(
                        Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        Uri.fromParts("package", context.packageName, null),
                    ),
                )
            }) { Text("Open system settings") }
        }
    }
}

@Composable
private fun Main(model: AppViewModel, access: PhotoAccess, onWiden: () -> Unit) {
    val saved = rememberSaveableStateHolder()
    val top = model.stack.lastOrNull()
    // The viewer lies over the screen it was opened from, which stays put underneath.
    val base = model.stack.lastOrNull { it !is Screen.Viewer }
    BackHandler(enabled = model.selecting || model.stack.isNotEmpty() || model.tab != Tab.Library) {
        when {
            model.selecting && top !is Screen.Viewer -> model.stopSelecting()
            model.stack.isNotEmpty() -> model.back()
            else -> model.show(Tab.Library)
        }
    }

    AnimatedContent(
        targetState = base ?: model.tab,
        transitionSpec = { fadeIn() togetherWith fadeOut() },
        label = "screen",
    ) { target ->
        saved.SaveableStateProvider(target.toString()) {
            when (target) {
                Tab.Library -> LibraryScreen(model, access, onWiden)
                Tab.Albums -> AlbumsScreen(model)
                Tab.Nearby -> NearbyScreen(model)
                Screen.Search -> SearchScreen(model)
                Screen.Settings -> SettingsScreen(model)
                is Screen.Album -> AlbumScreen(model, target.source)
            }
        }
    }

    // Keeps scrolled text from running into the clock.
    if (base == Screen.Settings || base == null && model.tab != Tab.Library) TopFade(below = 12.dp)

    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) {
        AnimatedVisibility(
            visible = !model.selecting && base == null && top == null,
            enter = slideInVertically { it } + fadeIn(),
            exit = slideOutVertically { it } + fadeOut(),
        ) { TabBar(model) }
    }

    val focus = LocalFocusManager.current
    LaunchedEffect(top) { if (top is Screen.Viewer) focus.clearFocus() }
    AnimatedContent(
        targetState = top as? Screen.Viewer,
        transitionSpec = {
            (fadeIn() + scaleIn(initialScale = 0.94f)) togetherWith (fadeOut() + scaleOut(targetScale = 0.94f))
        },
        label = "viewer",
    ) { viewer ->
        if (viewer != null) VibeTheme(dark = true) { ViewerScreen(model, viewer) }
    }

    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) {
        // Clear of the buttons below it, which are taller under a photo.
        UndoBar(model, Modifier.navigationBarsPadding().padding(bottom = if (top is Screen.Viewer) 160.dp else 100.dp))
    }

    model.toSend?.let { toSend ->
        val keepDetails = model.settings.collectAsStateWithLifecycle().value.keepDetails
        val payload by produceState<Payload?>(null, toSend) {
            value = when (toSend) {
                is ToSend.Text -> Payload.Text(toSend.text)
                is ToSend.Uris -> withContext(Dispatchers.IO) {
                    Payload.Files(context(model).nearby.outgoing.describe(toSend.uris), keepDetails)
                }
            }
        }
        payload?.let { ready ->
            SendSheet(ready, onClose = {
                model.toSend = null
                model.stopSelecting()
            })
        }
    }
}

private fun context(model: AppViewModel) = model.getApplication<android.app.Application>().app

@Composable
private fun TabBar(model: AppViewModel) {
    val incoming by LocalContext.current.app.nearby.busy.collectAsStateWithLifecycle()
    Surface(
        Modifier.navigationBarsPadding().padding(bottom = 14.dp),
        shape = CircleShape,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        shadowElevation = 10.dp,
    ) {
        Row(Modifier.padding(6.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            TabButton(Tab.Library, Icons.Rounded.PhotoLibrary, model)
            TabButton(Tab.Albums, Icons.Rounded.CollectionsBookmark, model)
            TabButton(Tab.Nearby, Icons.Rounded.WifiTethering, model, dot = incoming)
        }
    }
}

@Composable
private fun TabButton(tab: Tab, icon: ImageVector, model: AppViewModel, dot: Boolean = false) {
    val chosen = model.tab == tab
    val background by animateColorAsState(
        if (chosen) MaterialTheme.colorScheme.primary else Color.Transparent,
        label = "tab",
    )
    val content = if (chosen) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant
    Row(
        Modifier
            .clip(CircleShape)
            .background(background)
            .selectable(selected = chosen, role = Role.Tab) { model.show(tab) }
            .padding(horizontal = 18.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box {
            Icon(icon, if (chosen) null else tab.label, Modifier.size(22.dp), content)
            if (dot && !chosen) {
                Box(
                    Modifier
                        .align(Alignment.TopEnd)
                        .size(8.dp)
                        .background(MaterialTheme.colorScheme.primary, CircleShape),
                )
            }
        }
        AnimatedVisibility(chosen) {
            Text(tab.label, color = content, style = MaterialTheme.typography.labelLarge, maxLines = 1)
        }
    }
}

@Composable
internal fun Modifier.screenInsets(): Modifier = windowInsetsPadding(WindowInsets.safeDrawing)

/** For a bar across the top. In landscape the side of the screen can hold the camera or the navigation bar. */
@Composable
internal fun Modifier.topBarInsets(): Modifier =
    windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))

@Composable
internal fun Modifier.sideInsets(): Modifier =
    windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
