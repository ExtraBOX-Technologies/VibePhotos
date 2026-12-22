package tech.extrabox.vibephotos.data

import android.content.ContentResolver
import android.content.ContentUris
import android.content.Context
import android.database.ContentObserver
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.provider.MediaStore.Files.FileColumns
import android.provider.MediaStore.MediaColumns
import java.time.DateTimeException
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class MediaItem(
    val id: Long,
    val isVideo: Boolean,
    val name: String,
    val mimeType: String,
    /** When it was taken, or failing that when it arrived on the phone, in epoch milliseconds. */
    val time: Long,
    val version: Long,
    val size: Long,
    val width: Int,
    val height: Int,
    val durationMs: Long,
    val folderId: Long,
    val folder: String,
    val path: String,
    val isFavorite: Boolean,
    /** For something in Recently Deleted: when the system removes it for good, in milliseconds. */
    val expires: Long = 0,
) {
    val uri: Uri by lazy(LazyThreadSafetyMode.PUBLICATION) {
        ContentUris.withAppendedId(
            if (isVideo) {
                MediaStore.Video.Media.EXTERNAL_CONTENT_URI
            } else {
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI
            },
            id,
        )
    }
    val date: LocalDate = Instant.ofEpochMilli(time).atZone(ZoneId.systemDefault()).toLocalDate()
    val isScreenshot: Boolean get() = isScreenshotFolder(path)
    val isAnimated: Boolean get() = mimeType == "image/gif"
}

fun isScreenshotFolder(path: String) = path.contains("screenshots", ignoreCase = true)

private val NAME_DATE = Regex(
    """(?<!\d)((?:19|20)\d\d)([-_.]?)(0[1-9]|1[0-2])\2(0[1-9]|[12]\d|3[01])""" +
        """(?:[-_. T]{0,3}(?:at )?([01]\d|2[0-3])[-_.:]?([0-5]\d)[-_.:]?([0-5]\d))?""",
)

/**
 * The date cameras, screenshots and chat apps put in file names. Android leaves the capture date
 * empty when a photo does not say its time zone and was copied later, and the copy's date is wrong.
 */
fun timeInName(name: String, now: Instant = Instant.now()): Long? {
    val (year, _, month, day, hour, minute, second) = NAME_DATE.find(name)?.destructured ?: return null
    val time = try {
        LocalDateTime.of(
            year.toInt(),
            month.toInt(),
            day.toInt(),
            // Without a time, noon keeps it on the right day whatever happens to the time zone.
            hour.toIntOrNull() ?: 12,
            minute.toIntOrNull() ?: 0,
            second.toIntOrNull() ?: 0,
        ).atZone(ZoneId.systemDefault()).toInstant()
    } catch (_: DateTimeException) {
        return null
    }
    return time.toEpochMilli().takeIf { year.toInt() >= 1990 && time.isBefore(now.plusSeconds(86_400)) }
}

/** Everything on the phone, oldest first. */
data class Library(
    val items: List<MediaItem> = emptyList(),
    val trash: List<MediaItem> = emptyList(),
    val loaded: Boolean = false,
) {
    val byId: Map<Long, MediaItem> by lazy { items.associateBy { it.id } }
    val trashById: Map<Long, MediaItem> by lazy { trash.associateBy { it.id } }
}

/** Keeps [library] in step with the system's media index. */
class LibraryRepository(private val context: Context, private val scope: CoroutineScope) {
    private val mutableLibrary = MutableStateFlow(Library())

    /** About to be deleted, and already gone as far as anyone can see. */
    private val leaving = MutableStateFlow<Map<Long, Job>>(emptyMap())
    val library: StateFlow<Library> = combine(mutableLibrary, leaving) { library, leaving ->
        if (leaving.isEmpty()) library else library.copy(items = library.items.filter { it.id !in leaving })
    }.stateIn(scope, SharingStarted.Eagerly, Library())

    /** Deletes [items] after [delayMs], unless told to [keep] them. For phones without a trash. */
    fun removeSoon(items: List<MediaItem>, delayMs: Long) {
        val job = scope.launch(start = CoroutineStart.LAZY) {
            delay(delayMs)
            deleteDirectly(context, items.map { it.uri })
            mutableLibrary.value = withContext(Dispatchers.IO) { load() }
            leaving.update { it - items.map(MediaItem::id).toSet() }
        }
        leaving.update { it + items.associate { item -> item.id to job } }
        job.start()
    }

    fun keep(items: List<MediaItem>) {
        items.mapNotNull { leaving.value[it.id] }.distinct().forEach { it.cancel() }
        leaving.update { it - items.map(MediaItem::id).toSet() }
    }

    private val requests = Channel<Unit>(Channel.CONFLATED)
    private var watching = false

    /** Starts reading. Call again after the user grants or widens access. */
    fun refresh() {
        if (!watching) {
            watching = true
            scope.launch(Dispatchers.IO) {
                for (request in requests) {
                    mutableLibrary.value = load()
                    // Imports and bursts touch the index many times a second.
                    delay(SETTLE_MS)
                }
            }
            val observer = object : ContentObserver(null) {
                override fun onChange(selfChange: Boolean) {
                    requests.trySend(Unit)
                }
            }
            context.contentResolver.registerContentObserver(FILES, true, observer)
            context.contentResolver.registerContentObserver(
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI, true, observer,
            )
            context.contentResolver.registerContentObserver(
                MediaStore.Video.Media.EXTERNAL_CONTENT_URI, true, observer,
            )
        }
        requests.trySend(Unit)
    }

    private fun load(): Library {
        return Library(
            items = query(trashed = false).sortedWith(compareBy({ it.time }, { it.id })),
            trash = if (HAS_TRASH) query(trashed = true).sortedByDescending { it.expires } else emptyList(),
            loaded = true,
        )
    }

    private fun query(trashed: Boolean): List<MediaItem> {
        val columns = buildList {
            add(FileColumns._ID)
            add(FileColumns.MEDIA_TYPE)
            add(MediaColumns.DISPLAY_NAME)
            add(MediaColumns.MIME_TYPE)
            add(MediaColumns.DATE_TAKEN)
            add(MediaColumns.DATE_ADDED)
            add(MediaColumns.DATE_MODIFIED)
            add(MediaColumns.SIZE)
            add(MediaColumns.WIDTH)
            add(MediaColumns.HEIGHT)
            add(MediaColumns.ORIENTATION)
            add(MediaColumns.DURATION)
            add(MediaColumns.BUCKET_ID)
            add(MediaColumns.BUCKET_DISPLAY_NAME)
            add(MediaColumns.RELATIVE_PATH)
            if (HAS_TRASH) {
                add(MediaColumns.IS_FAVORITE)
                add(MediaColumns.DATE_EXPIRES)
            }
        }.toTypedArray()
        val arguments = Bundle().apply {
            putString(
                ContentResolver.QUERY_ARG_SQL_SELECTION,
                "${FileColumns.MEDIA_TYPE} IN " +
                    "(${FileColumns.MEDIA_TYPE_IMAGE}, ${FileColumns.MEDIA_TYPE_VIDEO})",
            )
            if (trashed) putInt(MediaStore.QUERY_ARG_MATCH_TRASHED, MediaStore.MATCH_ONLY)
        }
        val items = ArrayList<MediaItem>()
        val cursor = try {
            context.contentResolver.query(FILES, columns, arguments, null)
        } catch (_: SecurityException) {
            null
        }
        cursor?.use {
            fun column(name: String) = it.getColumnIndex(name)
            val id = column(FileColumns._ID)
            val type = column(FileColumns.MEDIA_TYPE)
            val name = column(MediaColumns.DISPLAY_NAME)
            val mime = column(MediaColumns.MIME_TYPE)
            val taken = column(MediaColumns.DATE_TAKEN)
            val added = column(MediaColumns.DATE_ADDED)
            val modified = column(MediaColumns.DATE_MODIFIED)
            val size = column(MediaColumns.SIZE)
            val width = column(MediaColumns.WIDTH)
            val height = column(MediaColumns.HEIGHT)
            val orientation = column(MediaColumns.ORIENTATION)
            val duration = column(MediaColumns.DURATION)
            val bucket = column(MediaColumns.BUCKET_ID)
            val bucketName = column(MediaColumns.BUCKET_DISPLAY_NAME)
            val path = column(MediaColumns.RELATIVE_PATH)
            val favorite = if (HAS_TRASH) column(MediaColumns.IS_FAVORITE) else -1
            val expires = if (HAS_TRASH) column(MediaColumns.DATE_EXPIRES) else -1
            items.ensureCapacity(it.count)
            while (it.moveToNext()) {
                val takenMs = it.getLong(taken)
                val fileName = it.getString(name).orEmpty()
                val fileTime = minOf(it.getLong(modified), it.getLong(added)) * 1000
                val sideways = it.getInt(orientation) % 180 != 0
                items += MediaItem(
                    id = it.getLong(id),
                    isVideo = it.getInt(type) == FileColumns.MEDIA_TYPE_VIDEO,
                    name = fileName,
                    mimeType = it.getString(mime) ?: "application/octet-stream",
                    time = if (takenMs > 0) takenMs else timeInName(fileName) ?: fileTime,
                    // Turning a photo leaves its date alone, and may change only one of these.
                    version = longArrayOf(it.getLong(modified), it.getLong(size), it.getLong(width), it.getLong(orientation))
                        .fold(0L) { sum, part -> sum * 31 + part },
                    size = it.getLong(size),
                    width = it.getInt(if (sideways) height else width),
                    height = it.getInt(if (sideways) width else height),
                    durationMs = it.getLong(duration),
                    folderId = it.getLong(bucket),
                    folder = it.getString(bucketName) ?: "Phone",
                    path = it.getString(path).orEmpty(),
                    isFavorite = favorite >= 0 && it.getInt(favorite) == 1,
                    expires = if (expires >= 0) it.getLong(expires) * 1000 else 0,
                )
            }
        }
        return items
    }

    companion object {
        /** Trash and favourites are part of Android from version 11. */
        val HAS_TRASH = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R

        private val FILES: Uri = MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL)
        private const val SETTLE_MS = 400L
    }
}
