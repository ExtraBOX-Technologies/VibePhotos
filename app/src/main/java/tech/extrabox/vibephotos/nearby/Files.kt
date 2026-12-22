package tech.extrabox.vibephotos.nearby

import android.content.ContentResolver
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.os.StatFs
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import androidx.exifinterface.media.ExifInterface
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.nio.channels.FileChannel
import java.time.DateTimeException
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import tech.extrabox.vibephotos.clean.Clean
import tech.extrabox.vibephotos.clean.NotCleanable
import tech.extrabox.vibephotos.edit.EditedFiles
import tech.extrabox.vibephotos.localsend.FileOffer
import tech.extrabox.vibephotos.localsend.FileSink
import tech.extrabox.vibephotos.localsend.OutgoingFile
import tech.extrabox.vibephotos.localsend.SavedFile
import tech.extrabox.vibephotos.localsend.safeFileName

/** Photos and videos share one album; everything else goes to Downloads. */
const val RECEIVED_MEDIA = "DCIM/Received"
private const val RECEIVED_FILES = "Download/Received"
private const val SPARE_BYTES = 50L * 1024 * 1024

private val EXIF_TIME = DateTimeFormatter.ofPattern("yyyy:MM:dd HH:mm:ss")

/** Puts received files where the gallery and other apps find them. */
class ReceivedFiles(private val context: Context) {
    private val resolver: ContentResolver = context.contentResolver

    fun open(file: FileOffer): FileSink {
        val free = StatFs(Environment.getExternalStorageDirectory().path).availableBytes
        if (free - SPARE_BYTES < file.size) throw IOException("Not enough space on the phone")

        val name = safeFileName(file.fileName)
        val type = mimeType(name, file.fileType)
        val isImage = type.startsWith("image/")
        val isVideo = type.startsWith("video/")
        val collection = when {
            isImage -> MediaStore.Images.Media.EXTERNAL_CONTENT_URI
            isVideo -> MediaStore.Video.Media.EXTERNAL_CONTENT_URI
            else -> MediaStore.Downloads.EXTERNAL_CONTENT_URI
        }
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, type)
            put(
                MediaStore.MediaColumns.RELATIVE_PATH,
                if (isImage || isVideo) RECEIVED_MEDIA else RECEIVED_FILES,
            )
            put(MediaStore.MediaColumns.IS_PENDING, 1)
            modifiedTime(file)?.let { put(MediaStore.MediaColumns.DATE_TAKEN, it) }
        }
        val uri = try {
            resolver.insert(collection, values)
        } catch (e: IllegalArgumentException) {
            throw IOException("The phone does not accept this kind of file", e)
        } catch (e: IllegalStateException) {
            throw IOException("Could not create the file", e)
        } ?: throw IOException("Could not create the file")

        val stream = try {
            resolver.openOutputStream(uri) ?: throw IOException("Could not write the file")
        } catch (e: IOException) {
            resolver.delete(uri, null, null)
            throw e
        }
        return object : FileSink {
            override val output = stream

            override fun commit(): SavedFile {
                ((if (isImage) takenTime(uri) else null) ?: modifiedTime(file))?.let { keepDate(uri, it) }
                resolver.update(
                    uri,
                    ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) },
                    null,
                    null,
                )
                return SavedFile(name, type, uri.toString())
            }

            override fun abort() {
                resolver.delete(uri, null, null)
            }
        }
    }

    /**
     * When a photo says it was taken. If it does not mention its time zone, Android only believes it when
     * the date of the file is about the same.
     */
    private fun takenTime(uri: Uri): Long? = try {
        resolver.openFileDescriptor(uri, "r")?.use { file ->
            val exif = ExifInterface(file.fileDescriptor)
            val time = exif.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL)?.let { LocalDateTime.parse(it.trim(), EXIF_TIME) }
            val zone = exif.getAttribute(ExifInterface.TAG_OFFSET_TIME_ORIGINAL)?.let { ZoneOffset.of(it.trim()) }
            time?.atZone(zone ?: ZoneId.systemDefault())?.toInstant()?.toEpochMilli()
        }
    } catch (_: IOException) {
        null
    } catch (_: DateTimeException) {
        null
    }

    /** Gives the copy the original's date, which Android also needs to place some photos in time. */
    private fun keepDate(uri: Uri, time: Long) {
        if (time <= 0 || time > System.currentTimeMillis()) return
        try {
            resolver.query(uri, arrayOf(MediaStore.MediaColumns.DATA), null, null, null)?.use {
                if (it.moveToFirst()) File(it.getString(0)).setLastModified(time)
            }
        } catch (_: SecurityException) {
            // The file is complete either way.
        }
    }

    private fun modifiedTime(file: FileOffer): Long? {
        val text = file.metadata?.modified ?: return null
        return runCatching { Instant.parse(text).toEpochMilli() }.getOrNull()
    }

    private fun mimeType(name: String, announced: String): String {
        val byName = MimeTypeMap.getSingleton()
            .getMimeTypeFromExtension(name.substringAfterLast('.', "").lowercase())
        return byName ?: announced.takeIf { it.matches(MIME) } ?: "application/octet-stream"
    }

    private companion object {
        val MIME = Regex("[a-z]+/[A-Za-z0-9.+-]+")
    }
}

/** Something about to be sent, with what the send sheet shows about it. */
data class Outgoing(val uri: Uri, val name: String, val mimeType: String, val size: Long) {
    val isMedia get() = mimeType.startsWith("image/") || mimeType.startsWith("video/")
}

/** What is known about the details in some files: the camera, the place and so on. */
class Details(
    /** The ones they cannot be removed from. */
    val stuck: List<Outgoing>,
    /** Whether any has them at all. */
    val found: Boolean,
)

/** Better to stop than to send what the user asked to leave out. */
class DetailsNotRemovable(name: String) : IOException("The details of $name cannot be removed")

/** Reads files for sending. Every call blocks. */
class OutgoingFiles(private val context: Context) {
    private val resolver: ContentResolver = context.contentResolver
    private val shared = EditedFiles(context)

    /** Worked out for the send sheet, and good for the sending itself. */
    private val cleaned = ConcurrentHashMap<Uri, Clean>()

    /** Copies of files that can only be read from start to end. */
    private val copies = ConcurrentHashMap<Uri, File>()

    /** Reads the name, type and size of files handed over by the gallery or another app. */
    fun describe(uris: List<Uri>): List<Outgoing> = uris.mapNotNull { uri ->
        // Another app could hand us a path into our own private files and have us send it away.
        if (uri.scheme != ContentResolver.SCHEME_CONTENT) return@mapNotNull null
        if (uri.authority?.startsWith(context.packageName) == true) return@mapNotNull null
        try {
            var name: String? = null
            resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
                if (it.moveToFirst()) name = it.getString(0)
            }
            val type = resolver.getType(uri) ?: "application/octet-stream"
            val size = resolver.openAssetFileDescriptor(uri, "r")?.use { it.length } ?: -1
            Outgoing(uri, name ?: fallbackName(type), type, size)
        } catch (_: IOException) {
            null
        } catch (_: SecurityException) {
            null
        }
    }

    private fun fallbackName(type: String): String {
        val extension = MimeTypeMap.getSingleton().getExtensionFromMimeType(type)
        return if (extension == null) "file" else "file.$extension"
    }

    /** Looks for details in [files], before anything is sent. */
    fun examine(files: List<Outgoing>): Details {
        val stuck = ArrayList<Outgoing>()
        var found = false
        for (file in files) {
            try {
                if (clean(file)?.found == true) found = true
            } catch (_: DetailsNotRemovable) {
                stuck += file
            } catch (_: IOException) {
                // Sending it will say so.
            } catch (_: SecurityException) {
                // The same.
            }
        }
        return Details(stuck, found || stuck.isNotEmpty())
    }

    /** How to read [file] without its details, or null if it is neither a photo nor a video. */
    private fun clean(file: Outgoing): Clean? {
        if (file.mimeType.startsWith("audio/")) return null
        cleaned[file.uri]?.let { return it }
        val clean = try {
            seekable(file.uri).use { Clean.of(it, taken(file.uri)) }
        } catch (_: NotCleanable) {
            throw DetailsNotRemovable(file.name)
        }
        if (clean == null && file.isMedia) throw DetailsNotRemovable(file.name)
        return clean?.also { cleaned[file.uri] = it }
    }

    /** Opens files for sending. [asTheyAre] go with their details although others do not. */
    fun prepare(files: List<Outgoing>, keepDetails: Boolean, asTheyAre: Set<Uri>): List<OutgoingFile> = files.map { file ->
        val keep = keepDetails || file.uri in asTheyAre
        val clean = if (keep) null else clean(file)
        // LocalSend announces each size before the data, so without one there has to be a copy.
        val copy = if (clean == null && file.size < 0) copy(file.uri) else null
        OutgoingFile(
            id = UUID.randomUUID().toString(),
            name = file.name,
            mimeType = file.mimeType,
            size = clean?.size ?: copy?.length() ?: length(file.uri, keep) ?: throw IOException("Unreadable"),
            modified = modified(file.uri),
            open = { clean?.open(seekable(file.uri)) ?: copy?.inputStream() ?: open(file.uri, keep) },
        )
    }

    /** Addresses under which other apps can read [files]: clean copies, unless there is nothing to remove. */
    suspend fun links(files: List<Outgoing>, keepDetails: Boolean, asTheyAre: Set<Uri>): List<Uri> {
        if (keepDetails) return files.map { it.uri }
        val clean = files.map { file -> if (file.uri in asTheyAre) null else clean(file)?.takeIf { it.found } }
        if (StatFs(context.cacheDir.path).availableBytes - SPARE_BYTES < clean.sumOf { it?.size ?: 0 }) {
            throw IOException("Not enough space on the phone")
        }
        return files.zip(clean) { file, version ->
            if (version == null) return@zip file.uri
            val copy = shared.place(file.name)
            try {
                version.open(seekable(file.uri)).use { input ->
                    copy.outputStream().use { output ->
                        val buffer = ByteArray(256 * 1024)
                        while (true) {
                            currentCoroutineContext().ensureActive()
                            val count = input.read(buffer)
                            if (count < 0) break
                            output.write(buffer, 0, count)
                        }
                    }
                }
            } catch (e: Exception) {
                copy.parentFile?.deleteRecursively()
                throw e
            }
            shared.link(copy)
        }
    }

    /** The place is only given out when asked for by name. */
    private fun original(uri: Uri): Uri {
        val isMedia = uri.authority == MediaStore.AUTHORITY
        val allowed = context.checkSelfPermission(
            android.Manifest.permission.ACCESS_MEDIA_LOCATION,
        ) == android.content.pm.PackageManager.PERMISSION_GRANTED
        return if (isMedia && allowed) MediaStore.setRequireOriginal(uri) else uri
    }

    private fun open(uri: Uri, keepDetails: Boolean) =
        resolver.openInputStream(if (keepDetails) original(uri) else uri)
            ?: throw IOException("Could not read the file")

    /** Opens a file for reading in any order. Other apps may only offer theirs from start to end. */
    private fun seekable(uri: Uri): FileChannel {
        copies[uri]?.let { return it.inputStream().channel }
        val file = try {
            resolver.openFileDescriptor(uri, "r")
        } catch (_: FileNotFoundException) {
            // It may be a part of a larger file.
            null
        }
        if (file != null && file.statSize >= 0) return ParcelFileDescriptor.AutoCloseInputStream(file).channel
        file?.close()
        return copy(uri).also { copies[uri] = it }.inputStream().channel
    }

    private fun length(uri: Uri, keepDetails: Boolean): Long? {
        return resolver.openAssetFileDescriptor(if (keepDetails) original(uri) else uri, "r")
            ?.use { it.length }
            ?.takeIf { it >= 0 }
    }

    private fun modified(uri: Uri) =
        number(uri, MediaStore.MediaColumns.DATE_MODIFIED)?.let { Instant.ofEpochSecond(it).toString() }

    private fun taken(uri: Uri) = number(uri, MediaStore.MediaColumns.DATE_TAKEN)?.takeIf { it > 0 }

    private fun number(uri: Uri, column: String): Long? {
        if (uri.authority != MediaStore.AUTHORITY) return null
        return resolver.query(uri, arrayOf(column), null, null, null)
            ?.use { if (it.moveToFirst() && !it.isNull(0)) it.getLong(0) else null }
    }

    private fun copy(uri: Uri): File {
        val target = File(cache().apply { mkdirs() }, UUID.randomUUID().toString())
        open(uri, keepDetails = false).use { input -> target.outputStream().use(input::copyTo) }
        return target
    }

    fun clearCache() {
        cleaned.clear()
        copies.clear()
        cache().listFiles()?.forEach { it.delete() }
    }

    private fun cache() = File(context.cacheDir, "outgoing")
}
