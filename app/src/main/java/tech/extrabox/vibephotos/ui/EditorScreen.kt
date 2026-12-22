package tech.extrabox.vibephotos.ui

import android.content.res.Configuration
import android.graphics.Matrix
import android.graphics.Paint
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.ReportDrawnWhen
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BorderColor
import androidx.compose.material.icons.rounded.CallMade
import androidx.compose.material.icons.rounded.Crop
import androidx.compose.material.icons.rounded.CropSquare
import androidx.compose.material.icons.rounded.Draw
import androidx.compose.material.icons.rounded.Rotate90DegreesCw
import androidx.compose.material.icons.rounded.Square
import androidx.compose.material.icons.rounded.TextFields
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.graphics.withSave
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlinx.coroutines.launch
import tech.extrabox.vibephotos.data.discard
import tech.extrabox.vibephotos.data.shareToApps
import tech.extrabox.vibephotos.edit.Area
import tech.extrabox.vibephotos.edit.EditModel
import tech.extrabox.vibephotos.edit.Edits
import tech.extrabox.vibephotos.edit.Grip
import tech.extrabox.vibephotos.edit.Mark
import tech.extrabox.vibephotos.edit.MarkPainter
import tech.extrabox.vibephotos.edit.Picture
import tech.extrabox.vibephotos.edit.Spot
import tech.extrabox.vibephotos.edit.Tool
import tech.extrabox.vibephotos.edit.dragged
import tech.extrabox.vibephotos.edit.drawPicture
import tech.extrabox.vibephotos.edit.fit
import tech.extrabox.vibephotos.edit.placement
import tech.extrabox.vibephotos.edit.with
import tech.extrabox.vibephotos.nearby.Outgoing
import tech.extrabox.vibephotos.nearby.Payload

/** Draw on, crop or turn a picture, then pass it on. */
@Composable
fun EditorScreen(model: EditModel, onClose: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var leaving by remember { mutableStateOf(false) }
    var sending by remember { mutableStateOf<Payload?>(null) }
    val sharing = rememberSharing()
    val leave = { if (model.unsaved || model.isNewScreenshot) leaving = true else onClose() }
    val change = rememberChangeRequest()
    val delete: () -> Unit = {
        model.picture?.let { picture ->
            change(picture.uri) { allowed ->
                scope.launch {
                    val gone = allowed && discard(context, picture.uri)
                    Toast.makeText(context, if (gone) "Screenshot deleted" else "The screenshot could not be deleted.", Toast.LENGTH_SHORT).show()
                    if (gone) onClose()
                }
            }
        }
    }
    val saveCopy = {
        model.save {
            Toast.makeText(context, "Saved a copy. The original is unchanged.", Toast.LENGTH_SHORT).show()
            onClose()
        }
    }
    val saveTurned = rememberTurnSaving(model.picture?.uri, replaceable = true, onCopy = saveCopy, onReplace = {
        model.replace { done ->
            val message = if (done) "Photo turned" else "This kind of file can't be turned without loss, so a copy was saved."
            Toast.makeText(context, message, if (done) Toast.LENGTH_SHORT else Toast.LENGTH_LONG).show()
            onClose()
        }
    })
    val save = {
        when {
            model.onlyTurned -> saveTurned()
            model.changed -> saveCopy()
            else -> {
                // A new screenshot with nothing drawn on it is already complete.
                Toast.makeText(context, "Screenshot saved", Toast.LENGTH_SHORT).show()
                onClose()
            }
        }
    }
    val share = {
        val original = model.picture
        if (model.changed || original == null) {
            model.finish { edited, link -> sharing.files(listOf(edited.outgoing(link))) }
        } else {
            sharing.uris(listOf(original.uri))
        }
    }
    BackHandler(onBack = leave)
    ReportDrawnWhen { model.picture != null }

    Column(Modifier.fillMaxSize().background(Color.Black)) {
        EditorBar(
            history = model.history,
            ready = model.picture != null && !model.busy,
            savable = model.changed || model.isNewScreenshot,
            onClose = leave,
            onUndo = model::undo,
            onRedo = model::redo,
            onSave = save,
            onShare = share,
            onNearby = {
                val original = model.picture
                if (model.changed || original == null) {
                    model.finish { edited, link -> sending = edited.payload(context, link) }
                } else {
                    scope.launch { sending = unchanged(context, original.uri) }
                }
            },
        )
        Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
            val picture = model.picture
            if (picture != null) Canvas(model, picture)
            if (picture == null && model.problem == null || model.busy) CircularProgressIndicator()
        }
        val controls = Modifier.sideInsets().navigationBarsPadding().padding(bottom = 6.dp)
        if (LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE) {
            // Height is scarce here, and it is what the picture needs.
            Row(controls, verticalAlignment = Alignment.CenterVertically) {
                Options(model, Modifier.weight(2f))
                Tools(model, Modifier.weight(3f))
            }
        } else {
            Column(controls) {
                Options(model, Modifier.fillMaxWidth())
                Tools(model, Modifier.fillMaxWidth())
            }
        }
    }

    sending?.let { SendSheet(it, onClose = { sending = null }) }
    if (leaving) {
        val stay = { leaving = false }
        val keep = {
            leaving = false
            save()
        }
        if (model.isNewScreenshot) {
            ScreenshotDialog(onStay = stay, onSave = keep, onDiscard = {
                leaving = false
                delete()
            })
        } else {
            LeaveDialog(copies = !model.onlyTurned, onStay = stay, onDiscard = onClose, onSave = keep)
        }
    }
    model.problem?.let { problem ->
        ProblemDialog(problem) { if (model.picture == null) onClose() else model.problem = null }
    }
}

@Composable
private fun Options(model: EditModel, modifier: Modifier) {
    Row(
        modifier.height(52.dp).padding(horizontal = 12.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        when (model.tool) {
            Tool.Crop -> {
                Hint("Drag the corners or sides", Modifier.weight(1f))
                TextButton({ model.commit(model.history.current.copy(crop = null)) }, enabled = model.shown.crop != null) {
                    Text("Whole picture")
                }
            }
            Tool.Cover -> Hint("Drag over anything private. It is gone from the copy you send.", Modifier.weight(1f))
            else -> {
                EditModel.COLORS.forEachIndexed { index, color ->
                    Dot(COLOR_NAMES[index], model.color == color, Modifier.weight(1f), { model.color = color }) {
                        Box(
                            Modifier
                                .size(26.dp)
                                .background(Color(color), CircleShape)
                                .border(1.dp, Color.White.copy(alpha = 0.45f), CircleShape),
                        )
                    }
                }
                Dot("Size: ${SIZE_NAMES[model.size]}", false, Modifier.weight(1f), {
                    model.size = (model.size + 1) % SIZE_NAMES.size
                }) {
                    Box(Modifier.size((8 + model.size * 7).dp).background(Color.White, CircleShape))
                }
            }
        }
    }
}

@Composable
private fun Hint(text: String, modifier: Modifier) {
    Text(
        text,
        modifier.padding(horizontal = 6.dp),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = TextAlign.Center,
    )
}

@Composable
private fun Dot(
    name: String,
    chosen: Boolean,
    modifier: Modifier,
    onClick: () -> Unit,
    content: @Composable () -> Unit,
) {
    Box(
        modifier
            .height(48.dp)
            .clip(RoundedCornerShape(14.dp))
            .clickable(role = Role.Button, onClick = onClick)
            .semantics {
                contentDescription = name
                selected = chosen
            },
        contentAlignment = Alignment.Center,
    ) {
        if (chosen) Box(Modifier.size(38.dp).border(2.dp, MaterialTheme.colorScheme.primary, CircleShape))
        content()
    }
}

@Composable
private fun Tools(model: EditModel, modifier: Modifier) {
    Row(modifier.padding(horizontal = 6.dp)) {
        val even = Modifier.weight(1f)
        ToolButton(Icons.Rounded.Rotate90DegreesCw, "Rotate", false, even, onClick = model::turn)
        Tool.entries.forEach { tool ->
            ToolButton(tool.icon, tool.label, model.tool == tool, even) { model.choose(tool) }
        }
    }
}

/** The picture itself. One finger uses the tool; two move and zoom. */
@Composable
private fun Canvas(model: EditModel, picture: Picture) {
    val painter = remember { MarkPainter() }
    val smooth = remember { Paint(Paint.FILTER_BITMAP_FLAG) }
    var writing by remember { mutableStateOf<Writing?>(null) }
    val framing by remember(picture) { derivedStateOf { model.seen(picture) to model.shown.turns } }

    // The photo keeps a layer of its own, which the graphics chip redraws only when it moves. Drawing
    // millions of pixels again under every movement of the pen is too much for an old phone.
    Canvas(
        Modifier
            .fillMaxSize()
            .clipToBounds()
            .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen },
    ) {
        val margin = MARGIN.toPx()
        val (seen, turns) = framing
        val pan = model.pan
        val placement =
            placement(seen, turns, size.width - margin * 2, size.height - margin * 2, model.zoom, pan.x, pan.y)
        drawIntoCanvas {
            it.nativeCanvas.withSave {
                translate(margin, margin)
                concat(placement)
                clipRect(seen.left, seen.top, seen.right, seen.bottom)
                drawPicture(picture.preview, picture.area, smooth)
            }
        }
    }
    Canvas(
        Modifier
            .fillMaxSize()
            .clipToBounds()
            .semantics { contentDescription = "The picture" }
            .pointerInput(picture) {
                val margin = MARGIN.toPx()
                awaitEachGesture {
                    val down = awaitFirstDown()
                    down.consume()
                    val width = size.width - margin * 2
                    val height = size.height - margin * 2
                    val seen = model.seen(picture)
                    val turns = model.shown.turns
                    val scale = fit(seen, turns, width, height) * model.zoom
                    val back = Matrix()
                    model.placement(picture, width, height).invert(back)
                    fun spot(at: Offset): Spot {
                        val point = floatArrayOf(at.x - margin, at.y - margin)
                        back.mapPoints(point)
                        return Spot(point[0], point[1])
                    }

                    val stroke = model.stroke(picture, spot(down.position), density / scale, painter)
                    var moved = false
                    var fingers = 1
                    while (true) {
                        val event = awaitPointerEvent()
                        event.changes.forEach { it.consume() }
                        val pressed = event.changes.filter { it.pressed }
                        if (pressed.size > 1) {
                            fingers = pressed.size
                            model.draft = null
                            if (model.tool != Tool.Crop) {
                                val centre = event.calculateCentroid() - Offset(size.width / 2f, size.height / 2f)
                                val zoom = (model.zoom * event.calculateZoom()).coerceIn(1f, MAX_ZOOM)
                                val grown = zoom / model.zoom
                                val pan = centre - (centre - model.pan) * grown + event.calculatePan()
                                model.zoom = zoom
                                model.pan = pan.within(seen, turns, width, height, zoom)
                            }
                        }
                        // Once a second finger has been down, the first no longer draws.
                        if (fingers > 1) {
                            if (pressed.isEmpty()) break
                            continue
                        }
                        val change = event.changes.first()
                        if ((change.position - down.position).getDistance() > viewConfiguration.touchSlop / 2) moved = true
                        if (moved) {
                            // The screen reports more points than frames. Using them all keeps fast curves round.
                            change.historical.forEach { stroke.move(spot(it.position)) }
                            stroke.move(spot(change.position))
                            model.draft = stroke.result(true)
                        }
                        if (pressed.isEmpty()) {
                            val tapped = stroke.tapped
                            if (!moved && tapped != null) {
                                model.draft = null
                                writing = tapped
                            } else {
                                model.commit(stroke.result(moved) ?: model.history.current)
                            }
                            break
                        }
                    }
                }
            },
    ) {
        val margin = MARGIN.toPx()
        val edits = model.shown
        val seen = model.seen(picture)
        val placement = model.placement(picture, size.width - margin * 2, size.height - margin * 2)
        drawIntoCanvas {
            val canvas = it.nativeCanvas
            canvas.withSave {
                translate(margin, margin)
                concat(placement)
                clipRect(seen.left, seen.top, seen.right, seen.bottom)
                edits.marks.forEach { mark -> painter.draw(this, mark) }
            }
        }
        if (model.tool == Tool.Crop) {
            val crop = edits.crop ?: picture.area
            val box = android.graphics.RectF(crop.left, crop.top, crop.right, crop.bottom)
            placement.mapRect(box)
            box.offset(margin, margin)
            cropFrame(box)
        }
    }

    writing?.let { open ->
        TextDialog(open.label.text, { writing = null }) { text ->
            writing = null
            val edits = model.history.current
            val others = edits.marks.filterNot { it === open.replaces }
            model.commit(edits.copy(marks = if (text.isBlank()) others else others + open.label.copy(text = text.trim())))
        }
    }
}

/** Text about to be typed, and the text it takes the place of, if any. */
private class Writing(val label: Mark.Label, val replaces: Mark.Label?)

/** What one finger is doing, from touching the picture to letting go. */
private class FingerWork(
    val tapped: Writing? = null,
    val move: (Spot) -> Unit = {},
    /** Null when there is nothing to change. The flag tells a drag from a tap. */
    val result: (Boolean) -> Edits?,
)

/** Starts using the current tool at [start]. [dp] is the size of one on the picture. */
private fun EditModel.stroke(picture: Picture, start: Spot, dp: Float, painter: MarkPainter): FingerWork {
    val edits = history.current
    val width = PEN_WIDTHS[size] * dp
    var end = start
    val follow = { spot: Spot -> end = spot }
    return when (tool) {
        Tool.Pen, Tool.Marker -> {
            val marker = tool == Tool.Marker
            var spots = listOf(start)
            FingerWork(move = { spots = spots.with(it, dp) }) {
                edits.plus(Mark.Line(spots, color, if (marker) width * 4 else width, marker))
            }
        }
        Tool.Arrow -> FingerWork(move = follow) { dragged ->
            if (dragged) edits.plus(Mark.Arrow(start, end, color, width)) else null
        }
        Tool.Frame -> FingerWork(move = follow) { dragged ->
            if (dragged) edits.plus(Mark.Frame(Area.between(start, end), color, width)) else null
        }
        Tool.Cover -> FingerWork(move = follow) { dragged ->
            if (dragged) edits.plus(Mark.Cover(Area.between(start, end))) else null
        }
        Tool.Text -> {
            val touched = edits.marks.filterIsInstance<Mark.Label>().lastOrNull { painter.touches(it, start, 10 * dp) }
            val seen = seen(picture)
            val label = touched ?: Mark.Label(
                text = "",
                middle = start,
                color = color,
                size = TEXT_SIZES[size] * dp,
                room = (if (edits.turns % 2 == 0) seen.width else seen.height) * 0.9f,
                turns = (4 - edits.turns) % 4,
            )
            FingerWork(Writing(label, touched), follow) { dragged ->
                if (touched == null || !dragged) return@FingerWork null
                val middle = Spot(touched.middle.x + end.x - start.x, touched.middle.y + end.y - start.y)
                edits.copy(marks = edits.marks.map { if (it === touched) touched.copy(middle = middle) else it })
            }
        }
        Tool.Crop -> {
            val crop = edits.crop ?: picture.area
            val grip = Grip.at(start, crop, 36 * dp)
            FingerWork(move = follow) { dragged ->
                if (grip == null || !dragged) return@FingerWork null
                val next = crop.dragged(grip, end.x - start.x, end.y - start.y, picture.area, 48 * dp)
                edits.copy(crop = next.takeIf { it != picture.area })
            }
        }
    }
}

/** The part of the picture on screen: all of it while cropping, else only what is kept. */
private fun EditModel.seen(picture: Picture): Area {
    return if (tool == Tool.Crop) picture.area else shown.crop ?: picture.area
}

private fun EditModel.placement(picture: Picture, width: Float, height: Float): Matrix =
    placement(seen(picture), shown.turns, width, height, zoom, pan.x, pan.y)

/** Stops a zoomed picture from being pushed off the screen. */
private fun Offset.within(seen: Area, turns: Int, width: Float, height: Float, zoom: Float): Offset {
    val scale = fit(seen, turns, width, height) * zoom
    val across = (if (turns % 2 == 0) seen.width else seen.height) * scale
    val down = (if (turns % 2 == 0) seen.height else seen.width) * scale
    val x = max(0f, (across - width) / 2)
    val y = max(0f, (down - height) / 2)
    return Offset(this.x.coerceIn(-x, x), this.y.coerceIn(-y, y))
}

private fun DrawScope.cropFrame(box: android.graphics.RectF) {
    val shade = Color.Black.copy(alpha = 0.6f)
    drawRect(shade, Offset.Zero, Size(size.width, box.top))
    drawRect(shade, Offset(0f, box.bottom), Size(size.width, size.height - box.bottom))
    drawRect(shade, Offset(0f, box.top), Size(box.left, box.height()))
    drawRect(shade, Offset(box.right, box.top), Size(size.width - box.right, box.height()))
    val thin = Color.White.copy(alpha = 0.35f)
    for (third in 1..2) {
        val x = box.left + box.width() * third / 3
        val y = box.top + box.height() * third / 3
        drawLine(thin, Offset(x, box.top), Offset(x, box.bottom))
        drawLine(thin, Offset(box.left, y), Offset(box.right, y))
    }
    drawRect(Color.White, Offset(box.left, box.top), Size(box.width(), box.height()), style = Stroke(1.5.dp.toPx()))
    val arm = min(22.dp.toPx(), min(abs(box.width()), abs(box.height())) / 3)
    val thick = 4.dp.toPx()
    for (x in listOf(box.left, box.right)) for (y in listOf(box.top, box.bottom)) {
        val inX = if (x == box.left) arm else -arm
        val inY = if (y == box.top) arm else -arm
        drawLine(Vibe.Lavender, Offset(x, y), Offset(x + inX, y), thick)
        drawLine(Vibe.Lavender, Offset(x, y), Offset(x, y + inY), thick)
    }
}

@Composable
private fun TextDialog(initial: String, onDismiss: () -> Unit, onText: (String) -> Unit) {
    var text by remember { mutableStateOf(TextFieldValue(initial, TextRange(initial.length))) }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    AlertDialog(
        onDismissRequest = onDismiss,
        text = {
            TextField(
                text,
                { if (it.text.length <= 500) text = it },
                Modifier.fillMaxWidth().focusRequester(focus),
                placeholder = { Text("Text") },
                maxLines = 5,
            )
        },
        confirmButton = { TextButton({ onText(text.text) }) { Text("Done") } },
        dismissButton = { TextButton(onDismiss) { Text("Cancel") } },
    )
}

private val Tool.icon: ImageVector
    get() = when (this) {
        Tool.Crop -> Icons.Rounded.Crop
        Tool.Pen -> Icons.Rounded.Draw
        Tool.Marker -> Icons.Rounded.BorderColor
        Tool.Arrow -> Icons.Rounded.CallMade
        Tool.Frame -> Icons.Rounded.CropSquare
        Tool.Text -> Icons.Rounded.TextFields
        Tool.Cover -> Icons.Rounded.Square
    }

private val MARGIN = 10.dp
private const val MAX_ZOOM = 10f
private val COLOR_NAMES = listOf("Red", "Yellow", "Green", "Blue", "White", "Black")
private val SIZE_NAMES = listOf("small", "medium", "large")
private val PEN_WIDTHS = listOf(2.5f, 5f, 9f)
private val TEXT_SIZES = listOf(18f, 28f, 42f)
