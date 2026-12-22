package tech.extrabox.vibephotos.ui

import android.content.res.Configuration
import android.net.Uri
import android.view.TextureView
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.ReportDrawnWhen
import androidx.annotation.OptIn
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.systemGestureExclusion
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material.icons.rounded.Rotate90DegreesCw
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.launch
import tech.extrabox.vibephotos.data.shareToApps
import tech.extrabox.vibephotos.edit.EditVideoModel
import tech.extrabox.vibephotos.edit.Video
import tech.extrabox.vibephotos.edit.preciseTime
import tech.extrabox.vibephotos.nearby.Outgoing
import tech.extrabox.vibephotos.nearby.Payload

/** Turn a video or cut its ends, then pass it on. */
@Composable
fun VideoEditorScreen(model: EditVideoModel, onClose: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var leaving by remember { mutableStateOf(false) }
    var sending by remember { mutableStateOf<Payload?>(null) }
    val sharing = rememberSharing()
    val video = model.video
    val preview = rememberPreview(video?.uri, model)
    val leave = { if (model.unsaved) leaving = true else onClose() }
    val saveCopy = {
        model.save {
            Toast.makeText(context, "Saved a copy. The original is unchanged.", Toast.LENGTH_SHORT).show()
            onClose()
        }
    }
    val saveTurned = rememberTurnSaving(model.video?.uri, model.video?.isWebM == false, onCopy = saveCopy, onReplace = {
        model.replace { done ->
            val message = if (done) "Video turned" else "This kind of file can't be turned without loss, so a copy was saved."
            Toast.makeText(context, message, if (done) Toast.LENGTH_SHORT else Toast.LENGTH_LONG).show()
            onClose()
        }
    })
    val save = {
        preview.pause()
        if (model.onlyTurned) saveTurned() else saveCopy()
    }
    val share = {
        preview.pause()
        if (model.changed || video == null) {
            model.finish { edited, link -> sharing.files(listOf(edited.outgoing(link))) }
        } else {
            sharing.uris(listOf(video.uri))
        }
    }
    val nearby: () -> Unit = {
        preview.pause()
        if (model.changed || video == null) {
            model.finish { edited, link -> sending = edited.payload(context, link) }
        } else {
            scope.launch { sending = unchanged(context, video.uri) }
        }
    }
    BackHandler(onBack = leave)
    ReportDrawnWhen { preview.started }

    Column(Modifier.fillMaxSize().background(Color.Black)) {
        EditorBar(
            history = model.history,
            ready = video != null && model.progress == null,
            changed = model.changed,
            onClose = leave,
            onUndo = {
                model.undo()
                preview.show(model.position)
            },
            onRedo = {
                model.redo()
                preview.show(model.position)
            },
            onSave = save,
            onShare = share,
            onNearby = nearby,
        )
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth().padding(10.dp), contentAlignment = Alignment.Center) {
            if (video != null) {
                val turns = model.shown.turns
                val shape = if (turns % 2 == 0) video.shape else 1 / video.shape
                val width = if (maxWidth / maxHeight > shape) maxHeight * shape else maxWidth
                val height = width / shape
                // The view itself keeps the shape of the video and is turned as a whole.
                AndroidView(
                    { TextureView(it) },
                    Modifier
                        .requiredSize(if (turns % 2 == 0) width else height, if (turns % 2 == 0) height else width)
                        .graphicsLayer { rotationZ = 90f * turns },
                    update = { preview.player?.setVideoTextureView(it) },
                )
            }
            if (!preview.started && model.problem == null && !preview.failed) CircularProgressIndicator()
            if (preview.failed) Text("This phone cannot play this video, but it may still be able to edit it.", color = Color.White)
        }
        if (video != null) {
            val controls = Modifier.sideInsets().navigationBarsPadding().padding(bottom = 6.dp)
            if (LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE) {
                Row(controls, verticalAlignment = Alignment.CenterVertically) {
                    Trimmer(model, video, preview, Modifier.weight(1f))
                    Buttons(model, preview, Modifier.width(190.dp))
                }
            } else {
                Column(controls) {
                    Trimmer(model, video, preview, Modifier.fillMaxWidth())
                    Buttons(model, preview, Modifier.fillMaxWidth())
                }
            }
        }
    }

    sending?.let { SendSheet(it, onClose = { sending = null }) }
    model.progress?.let { Writing(it, model::stop) }
    if (leaving) {
        LeaveDialog(copies = !model.onlyTurned, onStay = { leaving = false }, onDiscard = onClose, onSave = {
            leaving = false
            save()
        })
    }
    model.problem?.let { problem ->
        ProblemDialog(problem) { if (model.video == null) onClose() else model.problem = null }
    }
}

@Composable
private fun Writing(progress: Float, onStop: () -> Unit) {
    val view = LocalView.current
    DisposableEffect(view) {
        view.keepScreenOn = true
        onDispose { view.keepScreenOn = false }
    }
    AlertDialog(
        onDismissRequest = {},
        title = { Text("Making your video") },
        text = { LinearProgressIndicator({ progress }, Modifier.fillMaxWidth()) },
        confirmButton = { TextButton(onStop) { Text("Cancel") } },
    )
}

@Composable
private fun Buttons(model: EditVideoModel, preview: Preview, modifier: Modifier) {
    Row(modifier.padding(horizontal = 6.dp), horizontalArrangement = Arrangement.Center) {
        val even = Modifier.width(88.dp)
        ToolButton(Icons.Rounded.Rotate90DegreesCw, "Rotate", false, even, onClick = model::turn)
        ToolButton(Icons.Rounded.RestartAlt, "Start over", false, even, enabled = model.changed) {
            model.reset()
            preview.show(model.position)
        }
    }
}

/** Play, and the strip whose ends can be dragged. */
@Composable
private fun Trimmer(model: EditVideoModel, video: Video, preview: Preview, modifier: Modifier) {
    Column(modifier.padding(start = 4.dp, end = 14.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton({ if (preview.playing) preview.pause() else preview.play() }, Modifier.size(52.dp)) {
                Icon(
                    if (preview.playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                    if (preview.playing) "Pause" else "Play",
                    Modifier.size(34.dp),
                    Color.White,
                )
            }
            Strip(model, video, preview, Modifier.weight(1f))
        }
        Row(Modifier.fillMaxWidth().padding(start = 52.dp, top = 4.dp)) {
            val clip = model.shown
            val numbers = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum")
            val quiet = MaterialTheme.colorScheme.onSurfaceVariant
            Text(preciseTime(clip.start), Modifier.weight(1f), quiet, style = numbers)
            Text(preciseTime(clip.length), Modifier.weight(1f), Color.White, style = numbers, textAlign = TextAlign.Center)
            Text(preciseTime(clip.end), Modifier.weight(1f), quiet, style = numbers, textAlign = TextAlign.End)
        }
    }
}

private enum class Hold { Start, End, Playhead }

@Composable
private fun Strip(model: EditVideoModel, video: Video, preview: Preview, modifier: Modifier) {
    Canvas(
        modifier
            .height(56.dp)
            // The handles start at the edges of the screen, where Android would take a drag for Back.
            .systemGestureExclusion()
            .semantics {
                contentDescription = "Drag the ends to trim"
                stateDescription = "${preciseTime(model.shown.start)} to ${preciseTime(model.shown.end)}"
            }
            .pointerInput(video) {
                val bar = HANDLE.toPx()
                awaitEachGesture {
                    val down = awaitFirstDown()
                    down.consume()
                    val track = size.width - bar * 2
                    fun x(time: Long) = bar + track * time / video.length
                    fun time(x: Float) = ((x - bar) / track * video.length).toLong()

                    val before = model.history.current
                    val left = x(before.start) - bar / 2
                    val right = x(before.end) + bar / 2
                    val at = down.position.x
                    val nearest = if (abs(at - left) <= abs(at - right)) Hold.Start else Hold.End
                    val gap = if (nearest == Hold.Start) abs(at - left) else abs(at - right)
                    val hold = if (gap <= REACH.toPx()) nearest else Hold.Playhead
                    // The handle stays under the same part of the finger.
                    val offset = when (hold) {
                        Hold.Start -> at - x(before.start)
                        Hold.End -> at - x(before.end)
                        Hold.Playhead -> 0f
                    }
                    preview.scrub(true)
                    var now = at
                    while (true) {
                        val change = awaitPointerEvent().changes.first()
                        change.consume()
                        if (!change.pressed) break
                        if (change.position.x == now && hold != Hold.Playhead) continue
                        now = change.position.x
                        val target = time(now - offset)
                        when (hold) {
                            Hold.Start -> model.draft = before.startingAt(target)
                            Hold.End -> model.draft = before.endingAt(target, video.length)
                            Hold.Playhead -> Unit
                        }
                        preview.show(
                            when (hold) {
                                Hold.Start -> model.shown.start
                                // The very last moment has no picture.
                                Hold.End -> model.shown.end - 1
                                Hold.Playhead -> target.coerceIn(before.start, before.end)
                            },
                        )
                    }
                    preview.scrub(false)
                    model.commit(model.shown)
                }
            },
    ) {
        val bar = HANDLE.toPx()
        val track = size.width - bar * 2
        val clip = model.shown
        val start = bar + track * clip.start / video.length
        val end = bar + track * clip.end / video.length
        frames(model, bar, track)
        val shade = Color.Black.copy(alpha = 0.65f)
        drawRect(shade, Offset(bar, 0f), Size(start - bar, size.height))
        drawRect(shade, Offset(end, 0f), Size(size.width - bar - end, size.height))
        handles(start, end, bar)
        val playhead = (bar + track * model.position / video.length).coerceIn(start, end)
        drawLine(Color.Black.copy(alpha = 0.5f), Offset(playhead, 0f), Offset(playhead, size.height), 5.dp.toPx())
        drawLine(Color.White, Offset(playhead, 0f), Offset(playhead, size.height), 2.5.dp.toPx(), StrokeCap.Round)
    }
}

private fun DrawScope.frames(model: EditVideoModel, left: Float, track: Float) {
    val width = track / EditVideoModel.FRAMES
    drawRect(Color.White.copy(alpha = 0.08f), Offset(left, 0f), Size(track, size.height))
    model.frames.forEachIndexed { index, frame ->
        if (frame == null) return@forEachIndexed
        val image = frame.asImageBitmap()
        val x = left + index * width
        val scale = maxOf(width / image.width, size.height / image.height)
        val shown = Size(image.width * scale, image.height * scale)
        clipRect(x, 0f, x + width, size.height) {
            drawImage(
                image,
                dstOffset = IntOffset((x + (width - shown.width) / 2).roundToInt(), ((size.height - shown.height) / 2).roundToInt()),
                dstSize = IntSize(shown.width.roundToInt(), shown.height.roundToInt()),
            )
        }
    }
}

private fun DrawScope.handles(start: Float, end: Float, bar: Float) {
    val round = CornerRadius(9.dp.toPx())
    val edge = 3.dp.toPx()
    val frame = Path().apply { addRoundRect(RoundRect(Rect(start - bar, 0f, end + bar, size.height), round)) }
    clipPath(frame) {
        drawRect(Vibe.Lavender, Offset(start - bar, 0f), Size(bar, size.height))
        drawRect(Vibe.Lavender, Offset(end, 0f), Size(bar, size.height))
        drawRect(Vibe.Lavender, Offset(start, 0f), Size(end - start, edge))
        drawRect(Vibe.Lavender, Offset(start, size.height - edge), Size(end - start, edge))
    }
    val arm = 5.dp.toPx()
    val pen = Stroke(2.5.dp.toPx(), cap = StrokeCap.Round)
    for ((x, way) in listOf(start - bar / 2 to -1, end + bar / 2 to 1)) {
        val tip = x + way * arm / 3
        val tail = x - way * arm / 3
        drawPath(
            Path().apply {
                moveTo(tail, size.height / 2 - arm)
                lineTo(tip, size.height / 2)
                lineTo(tail, size.height / 2 + arm)
            },
            Vibe.Indigo,
            style = pen,
        )
    }
}

/** Plays the part that is kept, from the original file. */
@Stable
@OptIn(UnstableApi::class)
private class Preview(private val model: EditVideoModel) {
    var player by mutableStateOf<ExoPlayer?>(null)
    var playing by mutableStateOf(false)
    var started by mutableStateOf(false)
    var failed by mutableStateOf(false)

    fun play() {
        val clip = model.shown
        // Pressed at the end, it starts again.
        if (model.position >= clip.end - NEARLY || model.position < clip.start) show(clip.start)
        player?.play()
    }

    fun pause() {
        player?.pause()
    }

    fun show(time: Long) {
        model.position = time
        player?.seekTo(time)
    }

    /** Seeking for every movement of a finger needs a faster way than a single jump. */
    fun scrub(on: Boolean) {
        if (on) pause()
        player?.isScrubbingModeEnabled = on
    }

    fun follow() {
        val time = player?.currentPosition ?: return
        val clip = model.shown
        if (time >= clip.end || player?.playbackState == Player.STATE_ENDED) {
            pause()
            show(clip.start)
        } else {
            model.position = time
        }
    }
}

@OptIn(UnstableApi::class)
@Composable
private fun rememberPreview(uri: Uri?, model: EditVideoModel): Preview {
    val context = LocalContext.current
    val preview = remember(model) { Preview(model) }
    // Set after the phone's own video chip gives up, which some do on perfectly good files.
    var software by remember { mutableStateOf(false) }
    // Old phones have too few decoders to show a video and make new frames of it at once.
    val making = model.progress != null && model.history.current.start > 0
    DisposableEffect(uri, software, making) {
        if (uri == null || making) return@DisposableEffect onDispose {}
        val renderers = DefaultRenderersFactory(context).setEnableDecoderFallback(true)
        if (software) renderers.setMediaCodecSelector(MediaCodecSelector.PREFER_SOFTWARE)
        val player = ExoPlayer.Builder(context, renderers).build()
        player.addListener(object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                preview.playing = isPlaying
            }

            override fun onRenderedFirstFrame() {
                preview.started = true
            }

            override fun onPlayerError(error: PlaybackException) {
                val decoder = error.errorCode == PlaybackException.ERROR_CODE_DECODING_FAILED ||
                    error.errorCode == PlaybackException.ERROR_CODE_DECODER_INIT_FAILED
                if (decoder && !software) software = true else preview.failed = true
            }
        })
        player.setMediaItem(MediaItem.fromUri(uri), model.position)
        player.prepare()
        preview.player = player
        onDispose {
            preview.player = null
            preview.started = false
            player.release()
        }
    }
    LaunchedEffect(preview.playing) {
        while (preview.playing) {
            withFrameNanos {}
            preview.follow()
        }
        // It also stops by itself at the end of the file, which is no place to be left.
        if (preview.player?.playbackState == Player.STATE_ENDED) preview.follow()
    }
    LifecycleResumeEffect(preview) {
        onPauseOrDispose { preview.pause() }
    }
    return preview
}

private val HANDLE = 16.dp
private val REACH = 26.dp
private const val NEARLY = 60L
