package tech.extrabox.vibephotos.data

import java.time.LocalDate
import java.time.Month
import java.time.format.TextStyle
import java.util.Locale

/** A list of photos some screen shows. */
sealed interface Source {
    data object All : Source

    data object Favorites : Source

    data object Videos : Source

    data object Screenshots : Source

    data object OnThisDay : Source

    data object Trash : Source

    data class Folder(val id: Long, val name: String) : Source

    data class Own(val albumId: Long) : Source

    data class Search(val query: String) : Source
}

fun Source.items(
    library: Library,
    albums: List<Album>,
    today: LocalDate = LocalDate.now(),
): List<MediaItem> = when (this) {
    Source.All -> library.items
    Source.Favorites -> library.items.filter { it.isFavorite }
    Source.Videos -> library.items.filter { it.isVideo }
    Source.Screenshots -> library.items.filter { it.isScreenshot }
    Source.OnThisDay -> library.items.filter {
        it.date.year < today.year && it.date.month == today.month &&
            it.date.dayOfMonth == today.dayOfMonth && !it.isScreenshot
    }
    Source.Trash -> library.trash
    is Source.Folder -> library.items.filter { it.folderId == id }
    is Source.Own -> {
        val members = albums.find { it.id == albumId }?.itemIds.orEmpty()
        library.items.filter { it.id in members }
    }
    is Source.Search -> search(query, library.items, albums, today)
}

fun Source.title(albums: List<Album>): String = when (this) {
    Source.All -> "Library"
    Source.Favorites -> "Favourites"
    Source.Videos -> "Videos"
    Source.Screenshots -> "Screenshots"
    Source.OnThisDay -> "On this day"
    Source.Trash -> "Recently deleted"
    is Source.Folder -> name
    is Source.Own -> albums.find { it.id == albumId }?.name ?: "Album"
    is Source.Search -> query
}

private val MONTHS: Map<String, Month> = buildMap {
    for (month in Month.entries) {
        for (locale in setOf(Locale.ENGLISH, Locale.getDefault())) {
            put(month.getDisplayName(TextStyle.FULL, locale).lowercase(), month)
            put(month.getDisplayName(TextStyle.SHORT, locale).lowercase().removeSuffix("."), month)
        }
    }
}

/**
 * Every word has to match: a year, a month, a kind of item, or part of a file, folder or album name.
 * "videos march 2025" finds what it says.
 */
fun search(
    query: String,
    items: List<MediaItem>,
    albums: List<Album>,
    today: LocalDate = LocalDate.now(),
): List<MediaItem> {
    val words = query.lowercase().split(' ', ',').filter { it.isNotBlank() }
    if (words.isEmpty()) return emptyList()
    val tests: List<(MediaItem) -> Boolean> = words.map { word ->
        val month = MONTHS[word]
        val year = word.toIntOrNull()?.takeIf { it in 1900..2100 }
        val members = albums.filter { it.name.contains(word, ignoreCase = true) }
            .flatMapTo(HashSet()) { it.itemIds }
        fun byName(item: MediaItem) = item.name.contains(word, ignoreCase = true) ||
            item.folder.contains(word, ignoreCase = true) || item.id in members
        when {
            month != null -> { item -> item.date.month == month || byName(item) }
            year != null -> { item -> item.date.year == year || byName(item) }
            word == "today" -> { item -> item.date == today }
            word == "yesterday" -> { item -> item.date == today.minusDays(1) }
            word == "video" || word == "videos" -> { item -> item.isVideo }
            word == "photo" || word == "photos" -> { item -> !item.isVideo }
            word.startsWith("screenshot") -> { item -> item.isScreenshot }
            word.startsWith("favo") -> { item -> item.isFavorite || byName(item) }
            word == "gif" || word == "gifs" -> { item -> item.isAnimated }
            else -> ::byName
        }
    }
    return items.filter { item -> tests.all { it(item) } }
}
