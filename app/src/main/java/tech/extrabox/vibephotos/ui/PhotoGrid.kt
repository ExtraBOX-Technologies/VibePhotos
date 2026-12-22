package tech.extrabox.vibephotos.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitLongPressOrCancellation
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.changedToUp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import tech.extrabox.vibephotos.data.MediaItem
import tech.extrabox.vibephotos.data.thumbnail

/** The grid sizes a pinch steps through, from largest photos to smallest. */
val COLUMN_STEPS = listOf(2, 3, 4, 6, 9)

sealed interface GridRow {
    val key: Any

    data class Heading(val title: String, val date: LocalDate) : GridRow {
        override val key: Any get() = "heading-$date"
    }

    data class Photo(val item: MediaItem) : GridRow {
        override val key: Any get() = item.id
    }
}

private val DAY = DateTimeFormatter.ofPattern("EEEE d MMMM")
private val DAY_AND_YEAR = DateTimeFormatter.ofPattern("d MMMM yyyy")
private val MONTH = DateTimeFormatter.ofPattern("MMMM yyyy")

fun dayTitle(date: LocalDate, today: LocalDate): String = when {
    date == today -> "Today"
    date == today.minusDays(1) -> "Yesterday"
    date.year == today.year -> date.format(DAY)
    else -> date.format(DAY_AND_YEAR)
}

fun monthTitle(month: YearMonth): String = month.format(MONTH)

/** Puts a heading before each day, or each month once photos are too small for days. */
fun gridRows(items: List<MediaItem>, columns: Int, today: LocalDate = LocalDate.now()): List<GridRow> {
    val rows = ArrayList<GridRow>(items.size + 64)
    val byMonth = columns > 4
    var last: Any? = null
    for (item in items) {
        val group: Any = if (byMonth) YearMonth.from(item.date) else item.date
        if (group != last) {
            last = group
            rows += if (byMonth) {
                GridRow.Heading(monthTitle(YearMonth.from(item.date)), item.date)
            } else {
                GridRow.Heading(dayTitle(item.date, today), item.date)
            }
        }
        rows += GridRow.Photo(item)
    }
    return rows
}

/** What was deleted, under how long it is still there. It is in that order, not in that of when it was taken. */
fun trashRows(items: List<MediaItem>, today: LocalDate = LocalDate.now()): List<GridRow> =
    items.groupBy { Instant.ofEpochMilli(it.expires).atZone(ZoneId.systemDefault()).toLocalDate() }.flatMap { (date, gone) ->
        val days = ChronoUnit.DAYS.between(today, date)
        val title = if (days < 1) "Last day" else "${counted(days.toInt(), "day")} left"
        listOf(GridRow.Heading(title, date)) + gone.map(GridRow::Photo)
    }

/** How many times wider than tall the screen is, and 1 for a phone held upright. */
@Composable
fun wideness(): Float {
    val window = LocalConfiguration.current
    return maxOf(1f, window.screenWidthDp / window.screenHeightDp.toFloat())
}

/**
 * The wall of photos. Pinch to resize, tap to open, hold and drag to select a run of photos, and
 * drag along the right edge to travel through years quickly.
 */
@Composable
fun PhotoGrid(
    rows: List<GridRow>,
    state: LazyGridState,
    columns: Int,
    onColumns: (Int) -> Unit,
    selecting: Boolean,
    selection: Set<Long>,
    onSelect: (Set<Long>) -> Unit,
    onToggle: (Long) -> Unit,
    onOpen: (MediaItem) -> Unit,
    modifier: Modifier = Modifier,
    contentPadding: PaddingValues = PaddingValues(),
    header: (@Composable () -> Unit)? = null,
) {
    val offset = if (header == null) 0 else 1
    // The setting is for a phone held upright. On its side, more photos fit at about the same size.
    val across = (columns * wideness()).roundToInt()
    val haptics = LocalHapticFeedback.current
    val currentRows by rememberUpdatedState(rows)
    val currentSelection by rememberUpdatedState(selection)
    val currentSelecting by rememberUpdatedState(selecting)
    val currentColumns by rememberUpdatedState(columns)
    var pinch by remember { mutableFloatStateOf(1f) }
    var autoScroll by remember { mutableFloatStateOf(0f) }
    val shownPinch by animateFloatAsState(pinch, label = "pinch")

    fun photoIndexAt(position: Offset): Int? {
        val info = state.layoutInfo
        // Item offsets start after the top padding; touches are measured from the very top.
        val y = position.y + info.viewportStartOffset
        val hit = info.visibleItemsInfo.find {
            position.x >= it.offset.x && position.x <= it.offset.x + it.size.width &&
                y >= it.offset.y && y <= it.offset.y + it.size.height
        } ?: return null
        val index = hit.index - offset
        return index.takeIf { currentRows.getOrNull(it) is GridRow.Photo }
    }

    // The photo between the fingers stays there while the grid changes around it.
    var held by remember { mutableStateOf<Pair<Long, Float>?>(null) }
    fun hold(centre: Offset) {
        val info = state.layoutInfo
        val y = centre.y + info.viewportStartOffset
        val nearest = info.visibleItemsInfo
            .filter { currentRows.getOrNull(it.index - offset) is GridRow.Photo }
            .minByOrNull {
                val across = it.offset.x + it.size.width / 2f - centre.x
                val down = it.offset.y + it.size.height / 2f - y
                across * across + down * down
            } ?: return
        held = (currentRows[nearest.index - offset] as GridRow.Photo).item.id to y
    }
    SideEffect {
        val (id, y) = held ?: return@SideEffect
        if (state.layoutInfo.maxSpan == across) return@SideEffect
        held = null
        val index = rows.indexOfFirst { it is GridRow.Photo && it.item.id == id }
        val tile = state.layoutInfo.viewportSize.width / across
        if (index >= 0) state.requestScrollToItem(index + offset, (tile / 2 - y).roundToInt())
    }

    LaunchedEffect(autoScroll != 0f) {
        while (isActive && autoScroll != 0f) {
            state.scrollBy(autoScroll)
            delay(10)
        }
    }

    Box(modifier) {
        LazyVerticalGrid(
            columns = GridCells.Fixed(across),
            state = state,
            contentPadding = contentPadding,
            horizontalArrangement = Arrangement.spacedBy(3.dp),
            verticalArrangement = Arrangement.spacedBy(3.dp),
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    scaleX = shownPinch
                    scaleY = shownPinch
                }
                .pointerInput(Unit) {
                    awaitEachGesture {
                        awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                        var zoom = 1f
                        do {
                            val event = awaitPointerEvent(PointerEventPass.Initial)
                            if (event.changes.count { it.pressed } >= 2) {
                                zoom *= event.calculateZoom()
                                val step = COLUMN_STEPS.indexOf(currentColumns).coerceAtLeast(0)
                                val next = when {
                                    zoom > 1.28f -> COLUMN_STEPS.getOrNull(step - 1)
                                    zoom < 0.78f -> COLUMN_STEPS.getOrNull(step + 1)
                                    else -> null
                                }
                                if (next != null) {
                                    haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
                                    hold(event.calculateCentroid())
                                    onColumns(next)
                                    zoom = 1f
                                }
                                pinch = (1 + (zoom - 1) * 0.35f).coerceIn(0.9f, 1.12f)
                                event.changes.forEach { it.consume() }
                            }
                        } while (event.changes.any { it.pressed })
                        pinch = 1f
                    }
                }
                .pointerInput(Unit) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        // Touching a moving grid only stops it.
                        if (down.isConsumed) return@awaitEachGesture
                        val held = awaitLongPressOrCancellation(down.id)
                        val start = photoIndexAt(down.position)
                        if (held == null) {
                            val up = currentEvent.changes.find { it.id == down.id }
                            if (up != null && up.changedToUp() && start != null) {
                                up.consume()
                                val item = (currentRows[start] as GridRow.Photo).item
                                if (currentSelecting) onToggle(item.id) else onOpen(item)
                            }
                            return@awaitEachGesture
                        }
                        if (start == null) return@awaitEachGesture
                        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                        val before = currentSelection
                        val adding = (currentRows[start] as GridRow.Photo).item.id !in before
                        fun extend(end: Int) {
                            val run = minOf(start, end)..maxOf(start, end)
                            val ids = run.mapNotNull {
                                (currentRows.getOrNull(it) as? GridRow.Photo)?.item?.id
                            }
                            onSelect(if (adding) before + ids else before - ids.toSet())
                        }
                        extend(start)
                        val edge = 90.dp.toPx()
                        while (true) {
                            // Taken before the grid sees it, which would scroll instead.
                            val change = awaitPointerEvent(PointerEventPass.Initial)
                                .changes.find { it.id == held.id } ?: break
                            change.consume()
                            if (!change.pressed) break
                            photoIndexAt(change.position)?.let(::extend)
                            val top = change.position.y - contentPadding.calculateTopPadding().toPx()
                            val bottom = size.height -
                                contentPadding.calculateBottomPadding().toPx() - change.position.y
                            autoScroll = when {
                                top < edge -> -(edge - top) / 6
                                bottom < edge -> (edge - bottom) / 6
                                else -> 0f
                            }
                        }
                        autoScroll = 0f
                    }
                },
        ) {
            if (header != null) {
                item(key = "header", span = { GridItemSpan(maxLineSpan) }, contentType = "header") {
                    header()
                }
            }
            items(
                items = rows,
                key = { it.key },
                span = { GridItemSpan(if (it is GridRow.Heading) maxLineSpan else 1) },
                contentType = { it is GridRow.Heading },
            ) { row ->
                when (row) {
                    is GridRow.Heading -> Text(
                        row.title,
                        Modifier
                            .fillMaxWidth()
                            .padding(start = 14.dp, end = 14.dp, top = 20.dp, bottom = 8.dp)
                            .semantics { heading() },
                        style = MaterialTheme.typography.titleMedium,
                    )
                    is GridRow.Photo -> PhotoTile(
                        item = row.item,
                        small = columns > 4,
                        selected = selecting && row.item.id in selection,
                        selecting = selecting,
                        onClick = { if (selecting) onToggle(row.item.id) else onOpen(row.item) },
                        onHold = { onSelect(selection + row.item.id) },
                    )
                }
            }
        }
        Scrubber(rows, state, offset, contentPadding, Modifier.align(Alignment.CenterEnd))
    }
}

private val CORNERS = RoundedCornerShape(6.dp)
private val SMALL_CORNERS = RoundedCornerShape(3.dp)

@Composable
private fun PhotoTile(
    item: MediaItem,
    small: Boolean,
    selected: Boolean,
    selecting: Boolean,
    onClick: () -> Unit,
    onHold: () -> Unit,
) {
    val inset by animateFloatAsState(if (selected) 0.86f else 1f, label = "selected")
    val corners = if (small) SMALL_CORNERS else CORNERS
    Box(
        Modifier
            .aspectRatio(1f)
            // Touch is handled by the grid. This is how TalkBack and switches reach a tile.
            .clearAndSetSemantics {
                contentDescription = describe(item)
                this.selected = selected
                onClick {
                    onClick()
                    true
                }
                onLongClick {
                    onHold()
                    true
                }
            },
    ) {
        AsyncImage(
            model = item.thumbnail(),
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier
                .fillMaxSize()
                // One layer for both, as slow phones feel every layer on a screen full of tiles.
                .graphicsLayer {
                    scaleX = inset
                    scaleY = inset
                    shape = corners
                    clip = true
                }
                .background(MaterialTheme.colorScheme.surfaceContainer),
        )
        if (!small) {
            if (item.isVideo) {
                Text(
                    duration(item.durationMs),
                    Modifier
                        .align(Alignment.BottomEnd)
                        .padding(5.dp)
                        .background(Color.Black.copy(alpha = 0.5f), CircleShape)
                        .padding(horizontal = 7.dp, vertical = 2.dp),
                    style = MaterialTheme.typography.labelSmall,
                    color = Color.White,
                    fontWeight = FontWeight.SemiBold,
                )
            }
            if (item.isFavorite) {
                Icon(
                    Icons.Rounded.Favorite,
                    null,
                    Modifier.align(Alignment.BottomStart).padding(6.dp).size(15.dp),
                    Color.White,
                )
            }
        }
        if (selecting) {
            Box(
                Modifier
                    .align(Alignment.TopEnd)
                    .padding(if (small) 2.dp else 5.dp)
                    .size(if (small) 16.dp else 22.dp)
                    .background(
                        if (selected) MaterialTheme.colorScheme.primary else Color.Black.copy(alpha = 0.25f),
                        CircleShape,
                    )
                    .border(1.5.dp, Color.White, CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                if (selected) {
                    Icon(
                        Icons.Rounded.Check,
                        null,
                        Modifier.size(if (small) 11.dp else 15.dp),
                        MaterialTheme.colorScheme.onPrimary,
                    )
                }
            }
        }
    }
}

private fun describe(item: MediaItem): String {
    val kind = if (item.isVideo) "Video, ${duration(item.durationMs)}" else "Photo"
    val favorite = if (item.isFavorite) ", favourite" else ""
    return "$kind, ${item.date.format(DAY_AND_YEAR)}$favorite"
}

@Composable
private fun Scrubber(
    rows: List<GridRow>,
    state: LazyGridState,
    offset: Int,
    contentPadding: PaddingValues,
    modifier: Modifier = Modifier,
) {
    if (rows.size < 80) return
    val scope = rememberCoroutineScope()
    val currentRows by rememberUpdatedState(rows)
    var dragged by remember { mutableStateOf<Float?>(null) }
    var visible by remember { mutableStateOf(false) }
    val position by remember {
        derivedStateOf {
            val last = (state.layoutInfo.totalItemsCount - state.layoutInfo.visibleItemsInfo.size)
                .coerceAtLeast(1)
            (state.firstVisibleItemIndex.toFloat() / last).coerceIn(0f, 1f)
        }
    }
    LaunchedEffect(state.isScrollInProgress, dragged != null) {
        if (state.isScrollInProgress || dragged != null) {
            visible = true
        } else {
            delay(1200)
            visible = false
        }
    }
    BoxWithConstraints(modifier.padding(contentPadding).fillMaxHeight()) {
        val density = LocalDensity.current
        val handle = 46.dp
        val travel = with(density) { (maxHeight - handle).toPx() }.coerceAtLeast(1f)
        val now = dragged ?: position
        AnimatedVisibility(visible, enter = fadeIn(), exit = fadeOut()) {
            Box(Modifier.offset { IntOffset(0, (now * travel).roundToInt()) }) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (dragged != null) {
                        val row = currentRows.getOrNull((now * (currentRows.size - 1)).roundToInt())
                        val date = when (row) {
                            is GridRow.Heading -> row.date
                            is GridRow.Photo -> row.item.date
                            null -> null
                        }
                        if (date != null) {
                            Surface(
                                shape = CircleShape,
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.padding(end = 6.dp),
                            ) {
                                Text(
                                    monthTitle(YearMonth.from(date)),
                                    Modifier.padding(horizontal = 16.dp, vertical = 9.dp),
                                    style = MaterialTheme.typography.titleMedium,
                                )
                            }
                        }
                    }
                    Box(
                        Modifier
                            .pointerInput(travel) {
                                detectVerticalDragGestures(
                                    onDragStart = { dragged = position },
                                    onDragEnd = { dragged = null },
                                    onDragCancel = { dragged = null },
                                ) { change, amount ->
                                    change.consume()
                                    val next = ((dragged ?: position) + amount / travel).coerceIn(0f, 1f)
                                    dragged = next
                                    val target = (next * (currentRows.size - 1)).roundToInt() + offset
                                    scope.launch { state.scrollToItem(target) }
                                }
                            }
                            .width(30.dp)
                            .size(30.dp, handle),
                        contentAlignment = Alignment.CenterEnd,
                    ) {
                        Box(
                            Modifier
                                .padding(end = 4.dp)
                                .size(if (dragged != null) 8.dp else 5.dp, handle)
                                .background(MaterialTheme.colorScheme.primary, CircleShape),
                        )
                    }
                }
            }
        }
    }
}
