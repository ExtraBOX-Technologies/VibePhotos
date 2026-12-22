package tech.extrabox.vibephotos.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.CheckCircleOutline
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.DeleteForever
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.LibraryAdd
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material.icons.rounded.RemoveCircleOutline
import androidx.compose.material.icons.rounded.Restore
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.WifiTethering
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import java.time.YearMonth
import tech.extrabox.vibephotos.app
import tech.extrabox.vibephotos.data.MediaItem
import tech.extrabox.vibephotos.data.Source
import tech.extrabox.vibephotos.data.Thumbnail
import tech.extrabox.vibephotos.data.items
import tech.extrabox.vibephotos.data.thumbnail
import tech.extrabox.vibephotos.data.title

private enum class Span(val label: String) { Years("Years"), Months("Months"), All("All") }

@Composable
fun LibraryScreen(model: AppViewModel, access: PhotoAccess, onWiden: () -> Unit) {
    val library by model.library.collectAsStateWithLifecycle()
    val settings by model.settings.collectAsStateWithLifecycle()
    var span by rememberSaveable { mutableStateOf(Span.All) }
    var target by rememberSaveable { mutableStateOf<String?>(null) }

    if (!library.loaded) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
        return
    }
    if (library.items.isEmpty()) {
        EmptyState(
            Icons.Rounded.PhotoLibrary,
            "No photos yet",
            "Take a picture, or receive some from a device nearby.",
        ) { if (access == PhotoAccess.Some) TextButton(onWiden) { Text("Choose photos to show") } }
        return
    }
    val items = remember(library, settings.newestFirst) {
        if (settings.newestFirst) library.items.asReversed() else library.items
    }

    Box(Modifier.fillMaxSize()) {
        when (span) {
            Span.All -> {
                val rows = remember(items, settings.columns) { gridRows(items, settings.columns) }
                val start = remember {
                    target?.let { month ->
                        rows.indexOfFirst { it is GridRow.Photo && YearMonth.from(it.item.date).toString() == month }
                    }?.takeIf { it >= 0 } ?: if (settings.newestFirst) 0 else rows.size
                }
                val state = rememberLazyGridState(initialFirstVisibleItemIndex = start)
                val atEnd = start == rows.size
                LaunchedEffect(Unit) {
                    // The bars report their height only after the first layout, which moves the end.
                    if (atEnd) {
                        withFrameNanos { }
                        state.scrollToItem(rows.size)
                    }
                }
                StayAtNewest(items.size, state, settings.newestFirst)
                SelectableGrid(
                    model = model,
                    source = Source.All,
                    rows = rows,
                    state = state,
                    topPadding = 72,
                ) {
                    if (access == PhotoAccess.Some) {
                        Card(Modifier.padding(12.dp)) {
                            ListRow(
                                "Showing the photos you picked",
                                detail = "Tap to choose more, or allow all.",
                                onClick = onWiden,
                            )
                        }
                    }
                }
            }
            Span.Months -> Periods(
                groups = remember(items) { items.groupBy { YearMonth.from(it.date).toString() } },
                title = { monthTitle(YearMonth.parse(it)) },
                start = target,
                ratio = 1.7f,
                fromEnd = !settings.newestFirst,
            ) {
                target = it
                span = Span.All
            }
            Span.Years -> Periods(
                groups = remember(items) { items.groupBy { it.date.year.toString() } },
                title = { it },
                start = target?.take(4),
                ratio = 1.25f,
                fromEnd = !settings.newestFirst,
            ) { year ->
                target = items.first { it.date.year.toString() == year }.let { YearMonth.from(it.date).toString() }
                span = Span.Months
            }
        }
        if (!model.selecting) TopFade()
        if (!model.selecting) {
            Row(
                Modifier.fillMaxWidth().topBarInsets().padding(start = 12.dp, end = 4.dp, top = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                SpanPicker(span) {
                    if (it != Span.All) target = null
                    span = it
                }
                Box(Modifier.weight(1f))
                IconButton({ model.open(Screen.Search) }) { Icon(Icons.Rounded.Search, "Search") }
                if (span == Span.All) {
                    IconButton(model::startSelecting) { Icon(Icons.Rounded.CheckCircleOutline, "Select") }
                }
                IconButton({ model.open(Screen.Settings) }) { Icon(Icons.Rounded.Settings, "Settings") }
            }
        }
    }
}

/** Keeps the newest photo in view when one arrives and the user was already looking at the end. */
@Composable
private fun StayAtNewest(photos: Int, state: LazyGridState, newestFirst: Boolean) {
    var known by remember { mutableIntStateOf(photos) }
    var wasAtEnd by remember { mutableStateOf(true) }
    LaunchedEffect(state.canScrollForward, state.canScrollBackward, state.isScrollInProgress) {
        if (photos == known) {
            wasAtEnd = if (newestFirst) !state.canScrollBackward else !state.canScrollForward
        }
    }
    LaunchedEffect(photos) {
        if (photos > known && wasAtEnd) state.animateScrollToItem(if (newestFirst) 0 else state.layoutInfo.totalItemsCount)
        known = photos
    }
}

@Composable
fun TopFade(below: Dp = 72.dp) {
    val color = MaterialTheme.colorScheme.background
    val top = WindowInsets.safeDrawing.asPaddingValues().calculateTopPadding()
    Box(
        Modifier
            .fillMaxWidth()
            .background(Brush.verticalGradient(listOf(color, color.copy(alpha = 0.85f), color.copy(alpha = 0f))))
            .padding(top = top + below),
    )
}

@Composable
private fun SpanPicker(span: Span, onPick: (Span) -> Unit) {
    Surface(shape = CircleShape, color = MaterialTheme.colorScheme.surfaceContainerHigh) {
        Row(Modifier.padding(4.dp)) {
            for (option in Span.entries) {
                val chosen = option == span
                Text(
                    option.label,
                    Modifier
                        .clip(CircleShape)
                        .background(if (chosen) MaterialTheme.colorScheme.primary else Color.Transparent)
                        .selectable(chosen, role = Role.Tab) { onPick(option) }
                        .padding(horizontal = 14.dp, vertical = 7.dp),
                    style = MaterialTheme.typography.labelLarge,
                    color = if (chosen) {
                        MaterialTheme.colorScheme.onPrimary
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                )
            }
        }
    }
}

@Composable
private fun Periods(
    groups: Map<String, List<MediaItem>>,
    title: (String) -> String,
    start: String?,
    ratio: Float,
    fromEnd: Boolean,
    onOpen: (String) -> Unit,
) {
    val keys = remember(groups) { groups.keys.toList() }
    val first = keys.indexOf(start).takeIf { it >= 0 } ?: if (fromEnd) keys.lastIndex else 0
    val insets = WindowInsets.safeDrawing.asPaddingValues()
    LazyColumn(
        state = rememberLazyListState(first),
        modifier = Modifier.sideInsets(),
        contentPadding = PaddingValues(
            start = 14.dp,
            end = 14.dp,
            top = insets.calculateTopPadding() + 72.dp,
            bottom = insets.calculateBottomPadding() + 96.dp,
        ),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        items(keys, key = { it }) { key ->
            val items = groups.getValue(key)
            // A favourite says more about a month than whatever came first.
            val cover = items.firstOrNull { it.isFavorite }
                ?: items.filterNot { it.isScreenshot }.let { it.getOrNull(it.size / 2) }
                ?: items.first()
            Cover(
                cover,
                title(key),
                counted(items.size, "item"),
                Modifier.fillMaxWidth().aspectRatio(ratio * wideness()),
                large = true,
            ) { onOpen(key) }
        }
    }
}

/** A photo with a name written over it. */
@Composable
fun Cover(
    item: MediaItem?,
    title: String,
    detail: String,
    modifier: Modifier = Modifier,
    large: Boolean = false,
    onClick: () -> Unit,
) {
    Box(
        modifier
            .clip(RoundedCornerShape(if (large) 26.dp else 20.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .clickable(onClick = onClick),
    ) {
        if (item != null) {
            AsyncImage(
                item.thumbnail(Thumbnail.COVER),
                null,
                Modifier.fillMaxSize(),
                contentScale = ContentScale.Crop,
            )
        }
        Column(
            Modifier
                .align(Alignment.BottomStart)
                .fillMaxWidth()
                .background(Brush.verticalGradient(listOf(Color.Transparent, Vibe.Indigo.copy(alpha = 0.82f))))
                .padding(start = 16.dp, end = 16.dp, top = 36.dp, bottom = 14.dp),
        ) {
            Text(
                title,
                style = if (large) MaterialTheme.typography.headlineSmall else MaterialTheme.typography.titleMedium,
                color = Color.White,
                maxLines = 1,
                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
            )
            Text(detail, style = MaterialTheme.typography.bodySmall, color = Color.White.copy(alpha = 0.8f))
        }
    }
}

/** An album, or any other part of the library with a name. */
@Composable
fun AlbumScreen(model: AppViewModel, source: Source) {
    val library by model.library.collectAsStateWithLifecycle()
    val albums by model.albums.collectAsStateWithLifecycle()
    val settings by model.settings.collectAsStateWithLifecycle()
    val items = remember(library, albums, source) { source.items(library, albums) }
    val rows = remember(items, settings.columns) {
        if (source == Source.Trash) trashRows(items) else gridRows(items, settings.columns)
    }
    val menu = remember { mutableStateOf(false) }
    Box(Modifier.fillMaxSize()) {
        if (items.isEmpty() && library.loaded) {
            EmptyState(
                Icons.Rounded.PhotoLibrary,
                "Nothing here",
                when (source) {
                    Source.Trash -> "Deleted photos stay here for 30 days before they are gone for good."
                    is Source.Own -> "Select photos in your library, then choose Album to add them."
                    else -> "This part of your library is empty."
                },
            )
        } else {
            SelectableGrid(model, source, rows, rememberLazyGridState(), topPadding = 72) {
                if (source == Source.Trash) {
                    Text(
                        "Android removes these for good about 30 days after they were deleted.",
                        Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
        if (!model.selecting) TopFade()
        if (!model.selecting) {
            Row(
                Modifier.fillMaxWidth().topBarInsets().padding(horizontal = 4.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(model::back) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back") }
                Column(Modifier.weight(1f)) {
                    Text(source.title(albums), style = MaterialTheme.typography.titleLarge, maxLines = 1)
                    Text(
                        counted(items.size, "item"),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (items.isNotEmpty()) {
                    IconButton(model::startSelecting) { Icon(Icons.Rounded.CheckCircleOutline, "Select") }
                }
                if (source is Source.Own) AlbumMenu(model, source.albumId, source.title(albums), menu)
            }
        }
    }
}

/** A grid with the bars that appear while selecting. */
@Composable
fun SelectableGrid(
    model: AppViewModel,
    source: Source,
    rows: List<GridRow>,
    state: LazyGridState,
    topPadding: Int,
    header: @Composable () -> Unit = {},
) {
    val context = LocalContext.current
    val settings by model.settings.collectAsStateWithLifecycle()
    val insets = WindowInsets.safeDrawing.asPaddingValues()
    Box(Modifier.fillMaxSize()) {
        PhotoGrid(
            rows = rows,
            state = state,
            columns = settings.columns,
            onColumns = { columns -> context.app.settings.update { it.copy(columns = columns) } },
            selecting = model.selecting,
            selection = model.selection,
            onSelect = model::select,
            onToggle = model::toggle,
            onOpen = { model.open(Screen.Viewer(source, it.id)) },
            modifier = Modifier.sideInsets(),
            contentPadding = PaddingValues(
                top = insets.calculateTopPadding() + topPadding.dp,
                bottom = insets.calculateBottomPadding() + 104.dp,
            ),
            header = header,
        )
        AnimatedVisibility(
            model.selecting,
            Modifier.align(Alignment.TopCenter),
            enter = fadeIn(),
            exit = fadeOut(),
        ) {
            val all = rows.mapNotNull { (it as? GridRow.Photo)?.item?.id }
            Row(
                Modifier
                    .fillMaxWidth()
                    .background(MaterialTheme.colorScheme.background)
                    .topBarInsets()
                    .padding(horizontal = 4.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(model::stopSelecting) { Icon(Icons.Rounded.Close, "Stop selecting") }
                Text(
                    if (model.selection.isEmpty()) "Select photos" else counted(model.selection.size, "selected", "selected"),
                    Modifier.weight(1f),
                    style = MaterialTheme.typography.titleLarge,
                )
                val everything = model.selection.size == all.size
                TextButton({ model.select(if (everything) emptySet() else all.toSet()) }) {
                    Text(if (everything) "None" else "All")
                }
            }
        }
        AnimatedVisibility(
            model.selecting,
            Modifier.align(Alignment.BottomCenter),
            enter = slideInVertically { it } + fadeIn(),
            exit = slideOutVertically { it } + fadeOut(),
        ) { SelectionBar(model, source, rows) }
    }
}

@Composable
private fun SelectionBar(model: AppViewModel, source: Source, rows: List<GridRow>) {
    val context = LocalContext.current
    val actions = LocalPhotoActions.current
    var addingToAlbum by remember { mutableStateOf(false) }
    fun chosen() = rows.mapNotNull { (it as? GridRow.Photo)?.item }.filter { it.id in model.selection }
    val any = model.selection.isNotEmpty()
    val sharing = rememberSharing()
    Surface(
        Modifier.navigationBarsPadding().padding(horizontal = 12.dp).padding(bottom = 12.dp).fillMaxWidth(),
        shape = RoundedCornerShape(28.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        shadowElevation = 10.dp,
    ) {
        Row(Modifier.padding(6.dp)) {
            val even = Modifier.weight(1f)
            if (source == Source.Trash) {
                LabeledAction(Icons.Rounded.Restore, "Restore", {
                    actions.restore(chosen(), model::stopSelecting)
                }, even, any)
                LabeledAction(Icons.Rounded.DeleteForever, "Delete now", {
                    actions.deleteForever(chosen(), model::stopSelecting)
                }, even, any, MaterialTheme.colorScheme.error)
                return@Row
            }
            LabeledAction(Icons.Rounded.WifiTethering, "Nearby", {
                model.toSend = ToSend.Uris(chosen().map { it.uri })
            }, even, any, MaterialTheme.colorScheme.primary)
            LabeledAction(Icons.Rounded.Share, "Share", {
                sharing.uris(chosen().map { it.uri })
            }, even, any)
            if (actions.canFavorite) {
                LabeledAction(Icons.Rounded.Favorite, "Favourite", {
                    val items = chosen()
                    actions.setFavorite(items, items.any { !it.isFavorite }, model::stopSelecting)
                }, even, any)
            }
            if (source is Source.Own) {
                LabeledAction(Icons.Rounded.RemoveCircleOutline, "Remove", {
                    context.app.store.removeFromAlbum(source.albumId, model.selection)
                    model.stopSelecting()
                }, even, any)
            } else {
                LabeledAction(Icons.Rounded.LibraryAdd, "Album", { addingToAlbum = true }, even, any)
            }
            LabeledAction(Icons.Rounded.Delete, "Delete", {
                actions.delete(chosen(), model::stopSelecting)
            }, even, any, MaterialTheme.colorScheme.error)
        }
    }
    if (addingToAlbum) {
        AddToAlbum(model, model.selection) { added ->
            addingToAlbum = false
            if (added) model.stopSelecting()
        }
    }
}
