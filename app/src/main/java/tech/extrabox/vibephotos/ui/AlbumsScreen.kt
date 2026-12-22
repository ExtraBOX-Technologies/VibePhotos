package tech.extrabox.vibephotos.ui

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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Clear
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.PhotoAlbum
import androidx.compose.material.icons.rounded.Screenshot
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SuggestionChip
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.time.format.DateTimeFormatter
import tech.extrabox.vibephotos.app
import tech.extrabox.vibephotos.data.LibraryRepository
import tech.extrabox.vibephotos.data.MediaItem
import tech.extrabox.vibephotos.data.Source
import tech.extrabox.vibephotos.data.items

private data class Folder(val source: Source, val name: String, val items: List<MediaItem>)

@Composable
fun AlbumsScreen(model: AppViewModel) {
    val context = LocalContext.current
    val library by model.library.collectAsStateWithLifecycle()
    val albums by model.albums.collectAsStateWithLifecycle()
    var naming by remember { mutableStateOf(false) }
    val memories = remember(library) { Source.OnThisDay.items(library, emptyList()) }
    val own = remember(library, albums) {
        albums.map { album -> Source.Own(album.id).let { Folder(it, album.name, it.items(library, albums)) } }
    }
    val folders = remember(library) {
        library.items.groupBy { it.folderId }
            .map { (id, items) -> Folder(Source.Folder(id, items[0].folder), items[0].folder, items) }
            .sortedByDescending { it.items.last().time }
    }
    val insets = WindowInsets.safeDrawing.asPaddingValues()

    LazyVerticalGrid(
        columns = GridCells.Adaptive(150.dp),
        modifier = Modifier.fillMaxSize().sideInsets(),
        contentPadding = PaddingValues(
            start = 16.dp,
            end = 16.dp,
            top = insets.calculateTopPadding() + 14.dp,
            bottom = insets.calculateBottomPadding() + 100.dp,
        ),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        wide("title") { Text("Albums", style = MaterialTheme.typography.displaySmall) }
        if (memories.isNotEmpty()) {
            wide("memories") {
                val years = memories.map { it.date.year }.distinct()
                Cover(
                    memories.firstOrNull { it.isFavorite } ?: memories[memories.size / 2],
                    "On this day",
                    if (years.size == 1) "${years[0]}" else "${years.first()} to ${years.last()}",
                    Modifier.fillMaxWidth().aspectRatio(1.7f * wideness()),
                    large = true,
                ) { model.open(Screen.Album(Source.OnThisDay)) }
            }
        }
        wide("shortcuts") {
            Card {
                fun count(source: Source) = source.items(library, albums).size
                if (LibraryRepository.HAS_TRASH) {
                    Shortcut(Icons.Rounded.Favorite, "Favourites", count(Source.Favorites)) {
                        model.open(Screen.Album(Source.Favorites))
                    }
                }
                Shortcut(Icons.Rounded.Movie, "Videos", count(Source.Videos)) {
                    model.open(Screen.Album(Source.Videos))
                }
                Shortcut(Icons.Rounded.Screenshot, "Screenshots", count(Source.Screenshots)) {
                    model.open(Screen.Album(Source.Screenshots))
                }
                if (LibraryRepository.HAS_TRASH) {
                    Shortcut(Icons.Rounded.Delete, "Recently deleted", library.trash.size) {
                        model.open(Screen.Album(Source.Trash))
                    }
                }
            }
        }
        wide("own") {
            SectionTitle("Your albums") {
                TextButton({ naming = true }) {
                    Icon(Icons.Rounded.Add, null)
                    Text("New")
                }
            }
        }
        if (own.isEmpty()) {
            wide("none") {
                Text(
                    "Albums you make here collect photos without moving them.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        covers(own, model)
        wide("folders") { SectionTitle("On this phone") }
        covers(folders, model)
    }

    if (naming) {
        NameDialog("New album", "", "Create", onDismiss = { naming = false }) {
            context.app.store.createAlbum(it, emptyList())
            naming = false
        }
    }
}

private fun LazyGridScope.wide(key: String, content: @Composable () -> Unit) {
    item(key = key, span = { GridItemSpan(maxLineSpan) }) { content() }
}

private fun LazyGridScope.covers(folders: List<Folder>, model: AppViewModel) {
    items(folders, key = { it.source.toString() }) { folder ->
        Cover(
            folder.items.lastOrNull(),
            folder.name,
            counted(folder.items.size, "item"),
            Modifier.aspectRatio(1f),
        ) { model.open(Screen.Album(folder.source)) }
    }
}

@Composable
private fun Shortcut(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    title: String,
    count: Int,
    onClick: () -> Unit,
) {
    ListRow(title, icon = icon, onClick = onClick) {
        Text("%,d".format(count), color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
fun NameDialog(
    title: String,
    initial: String,
    confirm: String,
    onDismiss: () -> Unit,
    onName: (String) -> Unit,
) = EntryDialog(title, initial, confirm, onDismiss, onEntry = onName)

/** Asks for one short line of text, with what is there now selected so typing replaces it. */
@Composable
fun EntryDialog(
    title: String,
    initial: String,
    confirm: String,
    onDismiss: () -> Unit,
    digits: Boolean = false,
    hintWhenEmpty: String? = null,
    onEntry: (String) -> Unit,
) {
    var entry by remember { mutableStateOf(TextFieldValue(initial, TextRange(0, initial.length))) }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    val text = entry.text.trim()
    // A hint says what leaving it empty means, so only then is empty an answer.
    val valid = text.isNotEmpty() || hintWhenEmpty != null
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            TextField(
                entry,
                {
                    val allowed = if (digits) it.text.length <= 8 && it.text.all(Char::isDigit) else it.text.length <= 60
                    if (allowed) entry = it
                },
                Modifier.fillMaxWidth().focusRequester(focus),
                singleLine = true,
                supportingText = hintWhenEmpty?.let { { Text(it) } },
                keyboardOptions = KeyboardOptions(
                    capitalization = KeyboardCapitalization.Sentences,
                    keyboardType = if (digits) KeyboardType.Number else KeyboardType.Text,
                    imeAction = ImeAction.Done,
                ),
                keyboardActions = KeyboardActions { if (valid) onEntry(text) },
            )
        },
        confirmButton = { TextButton({ onEntry(text) }, enabled = valid) { Text(confirm) } },
        dismissButton = { TextButton(onDismiss) { Text("Cancel") } },
    )
}

@Composable
fun AlbumMenu(model: AppViewModel, albumId: Long, name: String, open: MutableState<Boolean>) {
    val store = LocalContext.current.app.store
    var renaming by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }
    Box {
        IconButton({ open.value = true }) { Icon(Icons.Rounded.MoreVert, "Album options") }
        DropdownMenu(open.value, { open.value = false }) {
            DropdownMenuItem({ Text("Rename") }, {
                open.value = false
                renaming = true
            })
            DropdownMenuItem({ Text("Delete album") }, {
                open.value = false
                deleting = true
            })
        }
    }
    if (renaming) {
        NameDialog("Rename album", name, "Rename", { renaming = false }) {
            store.renameAlbum(albumId, it)
            renaming = false
        }
    }
    if (deleting) {
        AlertDialog(
            onDismissRequest = { deleting = false },
            title = { Text("Delete “$name”?") },
            text = { Text("Only the album goes. The photos stay in your library.") },
            confirmButton = {
                TextButton({
                    deleting = false
                    store.deleteAlbum(albumId)
                    model.back()
                }) { Text("Delete album") }
            },
            dismissButton = { TextButton({ deleting = false }) { Text("Keep") } },
        )
    }
}

@Composable
fun AddToAlbum(model: AppViewModel, items: Set<Long>, onDone: (added: Boolean) -> Unit) {
    val store = LocalContext.current.app.store
    val albums by model.albums.collectAsStateWithLifecycle()
    var naming by remember { mutableStateOf(albums.isEmpty()) }
    if (naming) {
        NameDialog("New album", "", "Create", { onDone(false) }) {
            store.createAlbum(it, items)
            onDone(true)
        }
        return
    }
    AlertDialog(
        onDismissRequest = { onDone(false) },
        title = { Text("Add to album") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                ListRow("New album", icon = Icons.Rounded.Add, onClick = { naming = true })
                albums.forEach { album ->
                    ListRow(album.name, icon = Icons.Rounded.PhotoAlbum, onClick = {
                        store.addToAlbum(album.id, items)
                        onDone(true)
                    })
                }
            }
        },
        confirmButton = { TextButton({ onDone(false) }) { Text("Cancel") } },
    )
}

private val MONTH_NAME = DateTimeFormatter.ofPattern("MMMM yyyy")

@Composable
fun SearchScreen(model: AppViewModel) {
    val library by model.library.collectAsStateWithLifecycle()
    val albums by model.albums.collectAsStateWithLifecycle()
    val settings by model.settings.collectAsStateWithLifecycle()
    val focus = remember { FocusRequester() }
    val focusManager = LocalFocusManager.current
    val source = Source.Search(model.searchText)
    val found = remember(library, albums, source) { source.items(library, albums).asReversed() }
    val rows = remember(found, settings.columns) { gridRows(found, settings.columns) }
    LaunchedEffect(Unit) { if (model.searchText.isEmpty()) focus.requestFocus() }

    Box(Modifier.fillMaxSize()) {
        when {
            model.searchText.isBlank() -> Suggestions(library.items) { model.searchText = it }
            found.isEmpty() -> EmptyState(
                Icons.Rounded.Search,
                "Nothing found",
                "Try a month, a year, “videos”, or part of a file or album name.",
            )
            else -> SelectableGrid(model, source, rows, rememberLazyGridState(), topPadding = 76)
        }
        if (!model.selecting) TopFade()
        if (!model.selecting) {
            Row(
                Modifier.fillMaxWidth().topBarInsets().padding(start = 4.dp, end = 12.dp, top = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton({
                    model.searchText = ""
                    model.back()
                }) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back") }
                TextField(
                    model.searchText,
                    { model.searchText = it },
                    Modifier.weight(1f).focusRequester(focus),
                    placeholder = { Text("Month, year, album, file name") },
                    trailingIcon = {
                        if (model.searchText.isNotEmpty()) {
                            IconButton({ model.searchText = "" }) { Icon(Icons.Rounded.Clear, "Clear") }
                        }
                    },
                    singleLine = true,
                    shape = androidx.compose.foundation.shape.CircleShape,
                    colors = TextFieldDefaults.colors(
                        focusedIndicatorColor = Color.Transparent,
                        unfocusedIndicatorColor = Color.Transparent,
                        focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                        unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                    ),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions { focusManager.clearFocus() },
                )
            }
        }
    }
}

@Composable
private fun Suggestions(items: List<MediaItem>, onPick: (String) -> Unit) {
    val suggestions = remember(items) {
        buildList {
            if (items.any { it.isVideo }) add("Videos")
            if (items.any { it.isFavorite }) add("Favourites")
            if (items.any { it.isScreenshot }) add("Screenshots")
            addAll(items.asReversed().asSequence().map { it.date.format(MONTH_NAME) }.distinct().take(5))
            addAll(items.asReversed().asSequence().map { it.date.year.toString() }.distinct().take(6))
        }
    }
    val top = WindowInsets.safeDrawing.asPaddingValues().calculateTopPadding()
    Column(Modifier.padding(start = 20.dp, end = 20.dp, top = top + 88.dp)) {
        Text("Try", style = MaterialTheme.typography.titleMedium)
        androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            suggestions.forEach { SuggestionChip({ onPick(it) }, { Text(it) }) }
        }
    }
}
