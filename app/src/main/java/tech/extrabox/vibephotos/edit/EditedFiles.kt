package tech.extrabox.vibephotos.edit

import android.content.ContentResolver
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import androidx.core.content.FileProvider
import androidx.exifinterface.media.ExifInterface
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.util.UUID
import tech.extrabox.vibephotos.clean.turnInPlace
import tech.extrabox.vibephotos.data.isScreenshotFolder

/** Where edited copies are made, and how they reach the gallery and other apps. Every call blocks. */
class EditedFiles(private val context: Context) {
    private val resolver: ContentResolver = context.contentResolver

    /** A place to write an edited copy of [original]. */
    fun create(original: String?, extension: String): File = place(editedName(original, extension))

    /** A place to write a file called [name] that other apps can be given. */
    fun place(name: String): File {
        val own = File(folder(), UUID.randomUUID().toString()).apply { mkdirs() }
        return File(own, name.replace('/', '_').ifBlank { "file" })
    }

    /** Adds [file] to the gallery beside the [original], which is left alone. */
    fun save(original: Uri, file: File, mimeType: String): Uri {
        val isVideo = mimeType.startsWith("video/")
        var folder: String? = null
        var taken: Long? = null
        var modified: Long? = null
        if (isMedia(original)) {
            val columns = arrayOf(
                MediaStore.MediaColumns.RELATIVE_PATH,
                MediaStore.MediaColumns.DATE_TAKEN,
                MediaStore.MediaColumns.DATE_MODIFIED,
            )
            resolver.query(original, columns, null, null, null)?.use {
                if (it.moveToFirst()) {
                    folder = it.getString(0)
                    taken = it.getLong(1).takeIf { time -> time > 0 }
                    modified = it.getLong(2).takeIf { time -> time > 0 }
                }
            }
        }
        // Android only lets pictures and videos be added to these.
        val roots = listOfNotNull("DCIM/", "Pictures/", "Movies/".takeIf { isVideo })
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, file.name)
            put(MediaStore.MediaColumns.MIME_TYPE, mimeType)
            put(
                MediaStore.MediaColumns.RELATIVE_PATH,
                folder?.takeIf { path -> roots.any(path::startsWith) } ?: if (isVideo) "Movies/Edited" else "Pictures/Edited",
            )
            taken?.let { put(MediaStore.MediaColumns.DATE_TAKEN, it) }
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val collection =
            if (isVideo) MediaStore.Video.Media.EXTERNAL_CONTENT_URI else MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        val uri = try {
            resolver.insert(collection, values)
        } catch (e: IllegalStateException) {
            throw IOException("Could not create the file", e)
        } ?: throw IOException("Could not create the file")
        try {
            val output = resolver.openOutputStream(uri) ?: throw IOException("Could not write the file")
            output.use { file.inputStream().use { input -> input.copyTo(it) } }
        } catch (e: IOException) {
            resolver.delete(uri, null, null)
            throw e
        }
        modified?.let { keepDate(uri, it * 1000) }
        resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
        return uri
    }

    private fun keepDate(uri: Uri, time: Long) {
        try {
            resolver.query(uri, arrayOf(MediaStore.MediaColumns.DATA), null, null, null)?.use {
                if (it.moveToFirst()) File(it.getString(0)).setLastModified(time)
            }
        } catch (_: SecurityException) {
            // The copy is complete either way.
        }
    }

    /** Whether [uri] is a screenshot taken only just now. */
    fun isNewScreenshot(uri: Uri): Boolean {
        if (!isMedia(uri)) return false
        val columns = arrayOf(MediaStore.MediaColumns.RELATIVE_PATH, MediaStore.MediaColumns.DATE_ADDED)
        return resolver.query(uri, columns, null, null, null)?.use {
            it.moveToFirst() && isNewScreenshot(it.getString(0), it.getLong(1) * 1000, System.currentTimeMillis())
        } ?: false
    }

    /** An address other apps can read [file] from once they are given it. */
    fun link(file: File): Uri = FileProvider.getUriForFile(context, "${context.packageName}.files", file)

    /** Removes what earlier sessions shared. Another app may still be reading today's. */
    fun clearOld() {
        val limit = System.currentTimeMillis() - DAY_MS
        folder().listFiles()?.filter { it.lastModified() < limit }?.forEach { it.deleteRecursively() }
    }

    /** The address that also gives the place something was taken, where Android allows it. */
    fun withLocation(uri: Uri): Uri {
        val allowed = context.checkSelfPermission(android.Manifest.permission.ACCESS_MEDIA_LOCATION) ==
            PackageManager.PERMISSION_GRANTED
        return if (allowed && isMedia(uri)) MediaStore.setRequireOriginal(uri) else uri
    }

    /** A copy of [original] that is the same in everything but which way is up. Null if that is not possible for its kind. */
    fun turnedCopy(original: Uri, name: String?, extension: String, turns: Int): File? {
        val target = create(name, extension)
        val input = resolver.openInputStream(withLocation(original)) ?: throw IOException("Could not read the file")
        input.use { target.outputStream().use(it::copyTo) }
        val turned = RandomAccessFile(target, "rw").use { turnInPlace(it.channel, it.channel, turns) }
        if (!turned) target.parentFile?.deleteRecursively()
        return target.takeIf { turned }
    }

    /** Turns the [original] itself. False if that is not possible for its kind of file, which is then as it was. */
    fun turn(original: Uri, turns: Int): Boolean = changing(original, "rw") { file ->
        val both = file.fileDescriptor
        val turned = turnInPlace(FileInputStream(both).channel, FileOutputStream(both).channel, turns)
        if (turned || resolver.getType(original) != "image/jpeg") return@changing turned
        // It does not say yet which way is up, and has to be told.
        ExifInterface(both).run {
            turn(turns)
            saveAttributes()
        }
        true
    }

    /** Puts [file] in the place of the [original]. */
    fun replace(original: Uri, file: File) = changing(original, "rwt") { target ->
        FileOutputStream(target.fileDescriptor).use { output -> file.inputStream().use { it.copyTo(output) } }
    }

    private fun <T> changing(original: Uri, how: String, change: (ParcelFileDescriptor) -> T): T {
        var path: String? = null
        var modified = 0L
        if (isMedia(original)) {
            val columns = arrayOf(MediaStore.MediaColumns.DATA, MediaStore.MediaColumns.DATE_MODIFIED)
            resolver.query(original, columns, null, null, null)?.use {
                if (it.moveToFirst()) {
                    path = it.getString(0)
                    modified = it.getLong(1) * 1000
                }
            }
        }
        // The plain address, because the permission to change it is for that one only.
        val file = resolver.openFileDescriptor(original, how) ?: throw IOException("Could not open the file")
        val result = file.use { change(it).also { _ -> file.fileDescriptor.sync() } }
        path?.let {
            // By its date, some galleries put a photo in its place in time.
            if (modified > 0) File(it).setLastModified(modified)
            MediaScannerConnection.scanFile(context, arrayOf(it), null, null)
        }
        return result
    }

    private fun folder() = File(context.cacheDir, "edits")

    // With several users on the phone the address can start with a number, as in 10@media.
    private fun isMedia(uri: Uri) = uri.authority?.substringAfter('@') == MediaStore.AUTHORITY

    private companion object {
        const val DAY_MS = 24 * 60 * 60 * 1000L
    }
}

internal fun isNewScreenshot(folder: String?, added: Long, now: Long): Boolean =
    folder != null && isScreenshotFolder(folder) && now - added in 0..NEW_MS

/** Longer than anyone needs to get from taking a screenshot to editing it. */
private const val NEW_MS = 5 * 60 * 1000L

/** Unlike [ExifInterface.rotate], this also works on a picture that does not say yet which way is up. */
internal fun ExifInterface.turn(quarterTurns: Int) {
    if (getAttributeInt(ExifInterface.TAG_ORIENTATION, 0) in 1..8) return rotate(90 * quarterTurns)
    setAttribute(ExifInterface.TAG_ORIENTATION, listOf(1, 6, 3, 8)[quarterTurns % 4].toString())
}
