package tech.extrabox.vibephotos.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.view.TextureView
import androidx.activity.compose.LocalActivity
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.DeleteForever
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.LibraryAdd
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Restore
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.WifiTethering
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.MediaItem as PlayerItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import kotlin.math.abs
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import me.saket.telephoto.zoomable.DoubleClickToZoomListener
import me.saket.telephoto.zoomable.ZoomSpec
import me.saket.telephoto.zoomable.ZoomableContentLocation
import me.saket.telephoto.zoomable.coil3.ZoomableAsyncImage
import me.saket.telephoto.zoomable.rememberZoomableImageState
import me.saket.telephoto.zoomable.rememberZoomableState
import me.saket.telephoto.zoomable.zoomable
import tech.extrabox.vibephotos.EditActivity
import tech.extrabox.vibephotos.EditVideoActivity
import tech.extrabox.vibephotos.data.MediaItem
import tech.extrabox.vibephotos.data.PhotoDetails
import tech.extrabox.vibephotos.data.Source
import tech.extrabox.vibephotos.data.items
import tech.extrabox.vibephotos.data.openElsewhere
import tech.extrabox.vibephotos.data.openMap
import tech.extrabox.vibephotos.data.readDetails
import tech.extrabox.vibephotos.data.thumbnail

private val TIME = DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT)
private val FULL_DATE = DateTimeFormatter.ofLocalizedDate(FormatStyle.FULL)

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun ViewerScreen(model: AppViewModel, screen: Screen.Viewer) {
    val context = LocalContext.current
    val library by model.library.collectAsStateWithLifecycle()
    val albums by model.albums.collectAsStateWithLifecycle()
    val settings by model.settings.collectAsStateWithLifecycle()
    val items = remember(library, albums, screen.source, settings.newestFirst) {
        val list = screen.source.items(library, albums)
        val reversed = screen.source is Source.Search ||
            (screen.source == Source.All && settings.newestFirst)
        if (reversed) list.asReversed() else list
    }
    if (items.isEmpty()) {
        LaunchedEffect(Unit) { model.back() }
        return
    }
    val pager = rememberPagerState(
        initialPage = remember { items.indexOfFirst { it.id == screen.startId }.coerceAtLeast(0) },
    ) { items.size }
    val current = items[pager.currentPage.coerceIn(items.indices)]
    LaunchedEffect(items, model.restored) {
        val page = items.indexOfFirst { it.id == model.restored }
        if (page < 0) return@LaunchedEffect
        pager.scrollToPage(page)
        model.restored = null
    }
    DisposableEffect(Unit) { onDispose { model.restored = null } }
    val actions = LocalPhotoActions.current
    val sharing = rememberSharing()
    var chrome by rememberSaveable { mutableStateOf(true) }
    var info by remember { mutableStateOf(false) }
    var addingToAlbum by remember { mutableStateOf(false) }
    var muted by rememberSaveable { mutableStateOf(true) }
    SystemBars(chrome)

    var pulled by remember { mutableStateOf(false) }
    ViewerFrame(onClose = model::back, onInfo = { info = true }, onPulled = { pulled = it }) { onZoomed ->
        HorizontalPager(
            pager,
            Modifier.fillMaxSize(),
            pageSpacing = 18.dp,
            beyondViewportPageCount = 1,
            key = { items.getOrNull(it)?.id ?: it },
        ) { page ->
            val item = items.getOrNull(page) ?: return@HorizontalPager
            val active = pager.settledPage == page
            if (item.isVideo) {
                key(item.version) {
                    VideoPage(item.uri, item.thumbnail(), active, chrome, muted, { muted = it }, onZoomed) { chrome = !chrome }
                }
            } else {
                PhotoPage(item.uri, item.version, item.thumbnail().key, item.name, active, onZoomed) { chrome = !chrome }
            }
        }
    }

    Box(Modifier.fillMaxSize()) {
        AnimatedVisibility(chrome && !pulled, Modifier.align(Alignment.TopCenter), enter = fadeIn(), exit = fadeOut()) {
            ViewerTop(
                title = dayTitle(current.date, java.time.LocalDate.now()),
                detail = Instant.ofEpochMilli(current.time).atZone(ZoneId.systemDefault()).format(TIME),
                onClose = model::back,
            ) {
                if (actions.canFavorite && screen.source != Source.Trash) {
                    IconButton({ actions.setFavorite(listOf(current), !current.isFavorite) {} }) {
                        Icon(
                            if (current.isFavorite) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                            if (current.isFavorite) "Remove from favourites" else "Add to favourites",
                            tint = if (current.isFavorite) MaterialTheme.colorScheme.primary else Color.White,
                        )
                    }
                }
                ViewerMenu(current, onAlbum = { addingToAlbum = true })
            }
        }
        AnimatedVisibility(chrome && !pulled, Modifier.align(Alignment.BottomCenter), enter = fadeIn(), exit = fadeOut()) {
            Column(Modifier.bottomShade().navigationBarsPadding()) {
                Filmstrip(items, pager)
                Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp)) {
                    val even = Modifier.weight(1f)
                    if (screen.source == Source.Trash) {
                        LabeledAction(Icons.Rounded.Restore, "Restore", {
                            actions.restore(listOf(current)) {}
                        }, even)
                        LabeledAction(Icons.Rounded.DeleteForever, "Delete now", {
                            actions.deleteForever(listOf(current)) {}
                        }, even, tint = MaterialTheme.colorScheme.error)
                    } else {
                        LabeledAction(Icons.Rounded.WifiTethering, "Nearby", {
                            model.toSend = ToSend.Uris(listOf(current.uri))
                        }, even, tint = MaterialTheme.colorScheme.primary)
                        LabeledAction(Icons.Rounded.Share, "Share", {
                            sharing.uris(listOf(current.uri))
                        }, even)
                        LabeledAction(Icons.Rounded.Edit, "Edit", {
                            edit(context, current.uri, current.mimeType)
                        }, even)
                        LabeledAction(Icons.Rounded.Info, "Info", { info = true }, even)
                        LabeledAction(Icons.Rounded.Delete, "Delete", {
                            actions.delete(listOf(current)) {}
                        }, even)
                    }
                }
            }
        }
    }
    if (info) InfoSheet(current) { info = false }
    if (addingToAlbum) AddToAlbum(model, setOf(current.id)) { addingToAlbum = false }
}

private fun Modifier.bottomShade() = background(
    Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = 0.75f), Color.Black)),
)

/** Drag down to put the photo away, up for its details. */
@Composable
private fun ViewerFrame(
    onClose: () -> Unit,
    onInfo: () -> Unit,
    onPulled: (Boolean) -> Unit,
    content: @Composable (onZoomed: (Boolean) -> Unit) -> Unit,
) {
    val scope = rememberCoroutineScope()
    val offset = remember { Animatable(0f) }
    var zoomed by remember { mutableStateOf(false) }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val height = constraints.maxHeight.toFloat()
        // On the way out there is only the photo, as the buttons no longer belong to anything.
        LaunchedEffect(height) { snapshotFlow { offset.value > height / 40 }.collect(onPulled) }
        Box(
            Modifier
                .fillMaxSize()
                .graphicsLayer { alpha = 1f - (abs(offset.value) / height * 1.6f).coerceIn(0f, 0.9f) }
                .background(Color.Black),
        )
        Box(
            Modifier
                .fillMaxSize()
                .draggable(
                    rememberDraggableState { delta ->
                        if (!zoomed) scope.launch { offset.snapTo((offset.value + delta).coerceAtLeast(-height / 8)) }
                    },
                    Orientation.Vertical,
                    // Also takes what is left of a drag past the edge of a zoomed photo, or it would count as a tap.
                    onDragStopped = { velocity ->
                        when {
                            zoomed -> offset.animateTo(0f)
                            offset.value > height / 10 || velocity > 1400 -> onClose()
                            offset.value < -height / 16 || velocity < -1800 -> {
                                onInfo()
                                offset.animateTo(0f)
                            }
                            else -> offset.animateTo(0f)
                        }
                    },
                )
                .graphicsLayer {
                    translationY = offset.value
                    val shrink = 1f - (offset.value / height * 0.5f).coerceIn(0f, 0.4f)
                    scaleX = shrink
                    scaleY = shrink
                },
        ) { content { zoomed = it } }
    }
}

@Composable
private fun ViewerTop(
    title: String,
    detail: String?,
    onClose: () -> Unit,
    actions: @Composable () -> Unit = {},
) {
    Row(
        Modifier
            .fillMaxWidth()
            .background(Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0.7f), Color.Transparent)))
            .topBarInsets()
            .padding(horizontal = 4.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClose) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back", tint = Color.White) }
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleMedium, color = Color.White, maxLines = 1)
            if (detail != null) {
                Text(detail, style = MaterialTheme.typography.bodySmall, color = Color.White.copy(alpha = 0.75f))
            }
        }
        actions()
    }
}

@Composable
private fun ViewerMenu(item: MediaItem, onAlbum: () -> Unit) {
    val context = LocalContext.current
    var open by remember { mutableStateOf(false) }
    Box {
        IconButton({ open = true }) { Icon(Icons.Rounded.MoreVert, "More", tint = Color.White) }
        DropdownMenu(open, { open = false }) {
            DropdownMenuItem({ Text("Add to album") }, {
                open = false
                onAlbum()
            }, leadingIcon = { Icon(Icons.Rounded.LibraryAdd, null) })
            if (!item.isVideo) {
                DropdownMenuItem({ Text("Use as wallpaper or contact photo") }, {
                    open = false
                    openElsewhere(context, Intent.ACTION_ATTACH_DATA, item)
                })
            }
            DropdownMenuItem({ Text("Edit in another app") }, {
                open = false
                openElsewhere(context, Intent.ACTION_EDIT, item)
            })
            DropdownMenuItem({ Text("Open in another app") }, {
                open = false
                openElsewhere(context, Intent.ACTION_VIEW, item)
            })
        }
    }
}

@Composable
private fun Filmstrip(items: List<MediaItem>, pager: PagerState) {
    if (items.size < 2) return
    val scope = rememberCoroutineScope()
    val list = rememberLazyListState(pager.currentPage)
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val side = (maxWidth - 34.dp) / 2
        LaunchedEffect(pager.currentPage) { list.animateScrollToItem(pager.currentPage) }
        LazyRow(
            state = list,
            contentPadding = PaddingValues(horizontal = side),
            horizontalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            itemsIndexed(items, key = { _, item -> item.id }) { index, item ->
                val chosen = index == pager.currentPage
                AsyncImage(
                    item.thumbnail(),
                    null,
                    Modifier
                        .size(34.dp, 46.dp)
                        .graphicsLayer { alpha = if (chosen) 1f else 0.55f }
                        .clip(RoundedCornerShape(if (chosen) 8.dp else 4.dp))
                        .background(Color.White.copy(alpha = 0.1f))
                        .clickable { scope.launch { pager.scrollToPage(index) } },
                    contentScale = ContentScale.Crop,
                )
            }
        }
    }
}

@Composable
private fun PhotoPage(
    uri: Uri,
    version: Long,
    thumbnailKey: String?,
    name: String,
    active: Boolean,
    onZoomed: (Boolean) -> Unit,
    onTap: () -> Unit,
) {
    val zoom = rememberZoomableState(ZoomSpec(maxZoomFactor = 5f))
    val image = rememberZoomableImageState(zoom)
    val zoomed = (zoom.zoomFraction ?: 0f) > 0.01f
    LaunchedEffect(zoomed, active) { if (active) onZoomed(zoomed) else zoom.resetZoom() }
    ZoomableAsyncImage(
        model = ImageRequest.Builder(LocalContext.current)
            .data(uri)
            .memoryCacheKeyExtra("version", "$version")
            .placeholderMemoryCacheKey(thumbnailKey)
            .build(),
        contentDescription = name,
        modifier = Modifier.fillMaxSize(),
        state = image,
        onClick = { onTap() },
    )
}

@androidx.annotation.OptIn(UnstableApi::class)
@Composable
private fun VideoPage(
    uri: Uri,
    poster: Any?,
    active: Boolean,
    chrome: Boolean,
    muted: Boolean,
    onMuted: (Boolean) -> Unit,
    onZoomed: (Boolean) -> Unit,
    onTap: () -> Unit,
) {
    val context = LocalContext.current
    var shape by remember { mutableFloatStateOf(0f) }
    var playing by remember { mutableStateOf(false) }
    var started by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    // Set after the phone's own video chip gives up, which some do on perfectly good files.
    var software by remember(uri) { mutableStateOf(false) }
    var position by remember { mutableLongStateOf(0L) }
    var length by remember { mutableLongStateOf(0L) }

    // Only the page in view holds a decoder; slow phones have very few.
    val player = remember(uri, active, software) {
        if (active) {
            val renderers = DefaultRenderersFactory(context).setEnableDecoderFallback(true)
            if (software) renderers.setMediaCodecSelector(MediaCodecSelector.PREFER_SOFTWARE)
            ExoPlayer.Builder(context, renderers).build()
        } else {
            null
        }
    }
    DisposableEffect(player) {
        val listener = object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                playing = isPlaying
            }

            override fun onVideoSizeChanged(size: VideoSize) {
                if (size.height > 0) shape = size.width * size.pixelWidthHeightRatio / size.height
            }

            override fun onRenderedFirstFrame() {
                started = true
            }

            override fun onPlayerError(error: PlaybackException) {
                val decoder = error.errorCode == PlaybackException.ERROR_CODE_DECODING_FAILED ||
                    error.errorCode == PlaybackException.ERROR_CODE_DECODER_INIT_FAILED
                if (decoder && !software) software = true else failed = true
            }
        }
        player?.run {
            addListener(listener)
            repeatMode = Player.REPEAT_MODE_ONE
            setMediaItem(PlayerItem.fromUri(uri), position)
            volume = if (muted) 0f else 1f
            playWhenReady = true
            prepare()
        }
        onDispose {
            started = false
            player?.release()
        }
    }
    LaunchedEffect(player, muted) { player?.volume = if (muted) 0f else 1f }
    LaunchedEffect(player) {
        while (isActive && player != null) {
            position = player.currentPosition
            length = player.duration.coerceAtLeast(0)
            delay(200)
        }
    }
    LifecycleResumeEffect(player) {
        onPauseOrDispose { player?.pause() }
    }

    val zoom = rememberZoomableState(ZoomSpec(maxZoomFactor = 5f))
    val zoomed = (zoom.zoomFraction ?: 0f) > 0.01f
    LaunchedEffect(zoomed, active) { if (active) onZoomed(zoomed) else zoom.resetZoom() }
    var room by remember { mutableStateOf(IntSize.Zero) }
    LaunchedEffect(shape, room) {
        if (shape == 0f || room.width == 0 || room.height == 0) return@LaunchedEffect
        // As large as it is on the screen, so that small videos can be enlarged as much as others.
        val width = minOf(room.width.toFloat(), room.height * shape)
        zoom.setContentLocation(ZoomableContentLocation.scaledInsideAndCenterAligned(Size(width, width / shape)))
    }

    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        // The buttons stay where they are; only the video grows.
        Box(
            Modifier
                .fillMaxSize()
                .onSizeChanged { room = it }
                .zoomable(zoom, onClick = { onTap() }, onDoubleClick = DoubleClickToZoomListener.cycle(maxZoomFactor = 2.5f)),
            contentAlignment = Alignment.Center,
        ) {
            if (player != null) {
                AndroidView(
                    { TextureView(it) },
                    if (shape > 0) Modifier.aspectRatio(shape) else Modifier.fillMaxSize(),
                    update = { player.setVideoTextureView(it) },
                )
            }
            if (!started) {
                AsyncImage(poster, null, Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
            }
        }
        if (failed) {
            Text(
                "This phone cannot play this video.",
                Modifier.background(Color.Black.copy(alpha = 0.6f), CircleShape).padding(16.dp, 10.dp),
                color = Color.White,
            )
        }
        AnimatedVisibility(chrome && !failed, enter = fadeIn(), exit = fadeOut()) {
            IconButton(
                { player?.run { if (isPlaying) pause() else play() } },
                Modifier.size(68.dp).background(Color.Black.copy(alpha = 0.45f), CircleShape),
            ) {
                Icon(
                    if (playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                    if (playing) "Pause" else "Play",
                    Modifier.size(38.dp),
                    Color.White,
                )
            }
        }
        AnimatedVisibility(
            chrome && !failed,
            Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(bottom = 132.dp),
            enter = fadeIn(),
            exit = fadeOut(),
        ) {
            Row(
                Modifier.padding(horizontal = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(duration(position), Modifier.width(44.dp), Color.White, style = MaterialTheme.typography.labelMedium)
                Slider(
                    value = if (length > 0) position.toFloat() / length else 0f,
                    onValueChange = {
                        position = (it * length).toLong()
                        player?.seekTo(position)
                    },
                    modifier = Modifier.weight(1f),
                )
                Text(duration(length), color = Color.White, style = MaterialTheme.typography.labelMedium)
                IconButton({ onMuted(!muted) }) {
                    Icon(
                        if (muted) Icons.AutoMirrored.Rounded.VolumeOff else Icons.AutoMirrored.Rounded.VolumeUp,
                        if (muted) "Sound on" else "Sound off",
                        tint = Color.White,
                    )
                }
            }
        }
    }
}

@Composable
private fun SystemBars(visible: Boolean) {
    val window = LocalActivity.current?.window ?: return
    val dark = androidx.compose.foundation.isSystemInDarkTheme()
    val controller = remember(window) { WindowCompat.getInsetsController(window, window.decorView) }
    LaunchedEffect(visible) {
        controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        controller.isAppearanceLightStatusBars = false
        controller.isAppearanceLightNavigationBars = false
        val bars = WindowInsetsCompat.Type.systemBars()
        if (visible) controller.show(bars) else controller.hide(bars)
    }
    DisposableEffect(window) {
        onDispose {
            controller.show(WindowInsetsCompat.Type.systemBars())
            controller.isAppearanceLightStatusBars = !dark
            controller.isAppearanceLightNavigationBars = !dark
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun InfoSheet(item: MediaItem, onClose: () -> Unit) {
    val context = LocalContext.current
    val details by produceState(PhotoDetails(), item.uri) {
        value = if (item.isVideo) PhotoDetails() else readDetails(context, item.uri)
    }
    var noMap by remember { mutableStateOf(false) }
    ModalBottomSheet(onClose) {
        Column(
            Modifier.padding(horizontal = 24.dp).padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            val taken = Instant.ofEpochMilli(item.time).atZone(ZoneId.systemDefault())
            Column {
                Text(taken.format(FULL_DATE), style = MaterialTheme.typography.titleLarge)
                Text(taken.format(TIME), color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Detail(
                item.name,
                listOfNotNull(
                    "${item.width} × ${item.height}".takeIf { item.width > 0 },
                    "%.1f MP".format(item.width * item.height / 1e6).takeIf { item.width > 0 && !item.isVideo },
                    duration(item.durationMs).takeIf { item.isVideo },
                    fileSize(item.size),
                ).joinToString("  ·  "),
            )
            Detail("Folder", item.path.trimEnd('/').ifEmpty { item.folder })
            if (details.camera != null || details.exposure != null) {
                Detail(
                    details.camera ?: "Camera",
                    listOfNotNull(details.lens, details.exposure).joinToString("\n").ifEmpty { null },
                )
            }
            details.location?.let { (latitude, longitude) ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.weight(1f)) {
                        Detail("Location", "%.5f, %.5f".format(latitude, longitude))
                    }
                    TextButton({ noMap = !openMap(context, latitude, longitude) }) {
                        Text(if (noMap) "No map app installed" else "Open in maps")
                    }
                }
            }
        }
    }
}

@Composable
private fun Detail(title: String, text: String?) {
    Column {
        Text(title, style = MaterialTheme.typography.titleMedium)
        if (text != null) {
            Text(
                text,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** One item handed over by another app, such as the camera after taking a picture. */
@Composable
fun SingleViewer(uri: Uri, type: String, onClose: () -> Unit) {
    val context = LocalContext.current
    var chrome by rememberSaveable { mutableStateOf(true) }
    var muted by rememberSaveable { mutableStateOf(false) }
    var sending by remember { mutableStateOf(false) }
    val sharing = rememberSharing()
    // Editing may have turned the original, so it is read again afterwards.
    var editing by remember { mutableStateOf(false) }
    var edits by remember { mutableLongStateOf(System.nanoTime()) }
    LifecycleResumeEffect(Unit) {
        if (editing) edits = System.nanoTime()
        editing = false
        onPauseOrDispose { }
    }
    SystemBars(chrome)
    var pulled by remember { mutableStateOf(false) }
    ViewerFrame(onClose = onClose, onInfo = {}, onPulled = { pulled = it }) { onZoomed ->
        if (type.startsWith("video/")) {
            key(edits) { VideoPage(uri, null, true, chrome, muted, { muted = it }, onZoomed) { chrome = !chrome } }
        } else {
            PhotoPage(uri, edits, null, "Photo", true, onZoomed) { chrome = !chrome }
        }
    }
    Box(Modifier.fillMaxSize()) {
        AnimatedVisibility(chrome && !pulled, Modifier.align(Alignment.TopCenter), enter = fadeIn(), exit = fadeOut()) {
            ViewerTop("", null, onClose)
        }
        AnimatedVisibility(chrome && !pulled, Modifier.align(Alignment.BottomCenter), enter = fadeIn(), exit = fadeOut()) {
            Row(Modifier.bottomShade().navigationBarsPadding().fillMaxWidth().padding(12.dp)) {
                LabeledAction(Icons.Rounded.WifiTethering, "Nearby", { sending = true }, Modifier.weight(1f))
                LabeledAction(Icons.Rounded.Share, "Share", { sharing.uris(listOf(uri)) }, Modifier.weight(1f))
                LabeledAction(Icons.Rounded.Edit, "Edit", {
                    editing = true
                    edit(context, uri, type)
                }, Modifier.weight(1f))
            }
        }
    }
    if (sending) SendUris(listOf(uri)) { sending = false }
}

private fun edit(context: Context, uri: Uri, type: String) {
    val editor = if (type.startsWith("video/")) EditVideoActivity::class.java else EditActivity::class.java
    context.startActivity(Intent(Intent.ACTION_EDIT, uri, context, editor).putExtra(EditActivity.FROM_GALLERY, true))
}
