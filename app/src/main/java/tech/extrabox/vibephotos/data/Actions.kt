package tech.extrabox.vibephotos.data

import android.app.PendingIntent
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.provider.MediaStore.MediaColumns
import android.util.Log
import android.webkit.MimeTypeMap
import androidx.annotation.RequiresApi
import androidx.exifinterface.media.ExifInterface
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Android caps how many files one request can name. */
const val FILES_PER_REQUEST = 2000

/** Changes to photos that belong to other apps, which Android lets the user confirm. */
@RequiresApi(Build.VERSION_CODES.R)
object Requests {
    fun favorite(context: Context, uris: List<Uri>, on: Boolean): PendingIntent =
        MediaStore.createFavoriteRequest(context.contentResolver, uris, on)

    fun trash(context: Context, uris: List<Uri>, on: Boolean): PendingIntent =
        MediaStore.createTrashRequest(context.contentResolver, uris, on)

    fun change(context: Context, uris: List<Uri>): PendingIntent =
        MediaStore.createWriteRequest(context.contentResolver, uris)

    fun delete(context: Context, uris: List<Uri>): PendingIntent =
        MediaStore.createDeleteRequest(context.contentResolver, uris)
}

/** Android 10 has no trash and, with legacy storage, no request either. */
suspend fun deleteDirectly(context: Context, uris: List<Uri>): Int = withContext(Dispatchers.IO) {
    uris.sumOf { uri ->
        try {
            context.contentResolver.delete(uri, null, null)
        } catch (_: SecurityException) {
            0
        }
    }
}

fun shareToApps(context: Context, uris: List<Uri>, mimeType: String) {
    val intent = if (uris.size == 1) {
        Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, uris[0])
    } else {
        Intent(Intent.ACTION_SEND_MULTIPLE)
            .putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(uris))
    }
    intent.type = mimeType
    intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    intent.clipData = ClipData.newUri(context.contentResolver, "Photos", uris[0]).apply {
        uris.drop(1).forEach { addItem(ClipData.Item(it)) }
    }
    val chooser = Intent.createChooser(intent, null)
        // Our own entry would only lead back to the sheet the user just came from.
        .putExtra(
            Intent.EXTRA_EXCLUDE_COMPONENTS,
            arrayOf(android.content.ComponentName(context, "tech.extrabox.vibephotos.ShareActivity")),
        )
    context.startActivity(chooser)
}

fun commonType(types: List<String>): String {
    val distinct = types.distinct()
    if (distinct.size == 1) return distinct[0]
    return distinct.map { it.substringBefore('/') }.distinct().singleOrNull()?.let { "$it/*" } ?: "*/*"
}

/** Returns false if no app on the phone can do it. */
fun openElsewhere(context: Context, action: String, item: MediaItem): Boolean {
    val intent = Intent(action)
        .setDataAndType(item.uri, item.mimeType)
        .putExtra("mimeType", item.mimeType)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
    return try {
        context.startActivity(Intent.createChooser(intent, null))
        true
    } catch (_: ActivityNotFoundException) {
        false
    }
}

fun openMap(context: Context, latitude: Double, longitude: Double): Boolean {
    val place = Uri.parse("geo:$latitude,$longitude?q=$latitude,$longitude")
    return try {
        context.startActivity(Intent(Intent.ACTION_VIEW, place))
        true
    } catch (_: ActivityNotFoundException) {
        false
    }
}

data class PhotoDetails(
    val camera: String? = null,
    val lens: String? = null,
    val exposure: String? = null,
    val location: Pair<Double, Double>? = null,
)

suspend fun readDetails(context: Context, uri: Uri): PhotoDetails = withContext(Dispatchers.IO) {
    val allowed = context.checkSelfPermission(android.Manifest.permission.ACCESS_MEDIA_LOCATION) ==
        android.content.pm.PackageManager.PERMISSION_GRANTED
    val source = if (allowed && uri.authority == MediaStore.AUTHORITY) {
        MediaStore.setRequireOriginal(uri)
    } else {
        uri
    }
    try {
        context.contentResolver.openInputStream(source)?.use { stream ->
            val exif = ExifInterface(stream)
            fun text(tag: String) = exif.getAttribute(tag)?.trim()?.ifEmpty { null }
            val make = text(ExifInterface.TAG_MAKE)
            val model = text(ExifInterface.TAG_MODEL)
            val focal = exif.getAttributeDouble(ExifInterface.TAG_FOCAL_LENGTH, 0.0)
            val aperture = exif.getAttributeDouble(ExifInterface.TAG_F_NUMBER, 0.0)
            val seconds = exif.getAttributeDouble(ExifInterface.TAG_EXPOSURE_TIME, 0.0)
            val iso = exif.getAttributeInt(ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY, 0)
            PhotoDetails(
                camera = when {
                    model == null -> make
                    make == null || model.startsWith(make, ignoreCase = true) -> model
                    else -> "$make $model"
                },
                lens = text(ExifInterface.TAG_LENS_MODEL),
                exposure = listOfNotNull(
                    focal.takeIf { it > 0 }?.let { "%.1f mm".format(it) },
                    aperture.takeIf { it > 0 }?.let { "f/%.1f".format(it) },
                    seconds.takeIf { it > 0 }?.let {
                        if (it >= 0.4) "%.1f s".format(it) else "1/${Math.round(1 / it)} s"
                    },
                    iso.takeIf { it > 0 }?.let { "ISO $it" },
                ).joinToString("  ·  ").ifEmpty { null },
                location = exif.latLong?.let { it[0] to it[1] }?.takeIf { it != 0.0 to 0.0 },
            )
        } ?: PhotoDetails()
    } catch (_: IOException) {
        PhotoDetails()
    } catch (_: SecurityException) {
        PhotoDetails()
    } catch (_: UnsupportedOperationException) {
        PhotoDetails()
    }
}

/**
 * Whether Android has this down as another type than its name says. It goes by what is in a file, so it
 * takes every .mov for an MP4. When it moves such a file to the trash it also changes the name, to
 * .mov.mp4, and newer versions then refuse their own change without saying so. These files have to be
 * moved with [moveAsNamed].
 */
val MediaItem.isMislabelled: Boolean
    get() = typeOfName()?.let { it != mimeType && it.substringBefore('/') == mimeType.substringBefore('/') } ?: false

private fun MediaItem.typeOfName(): String? =
    MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.substringAfterLast('.', "").lowercase())

/** Moves files to the trash or out of it under the type that belongs to their name, which they then keep. */
@RequiresApi(Build.VERSION_CODES.R)
suspend fun moveAsNamed(context: Context, items: List<MediaItem>, toTrash: Boolean) = withContext(Dispatchers.IO) {
    for (item in items) {
        val change = ContentValues().apply {
            put(MediaColumns.IS_TRASHED, if (toTrash) 1 else 0)
            put(MediaColumns.MIME_TYPE, item.typeOfName())
        }
        try {
            context.contentResolver.update(item.uri, change, null)
        } catch (e: RuntimeException) {
            Log.w("VibePhotos", "Could not move a file to or from the trash", e)
        }
    }
}

/** Deletes one picture that may already be changed, to the trash where Android has one. Says whether it is gone. */
suspend fun discard(context: Context, uri: Uri): Boolean = withContext(Dispatchers.IO) {
    try {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            context.contentResolver.update(uri, ContentValues().apply { put(MediaColumns.IS_TRASHED, 1) }, null) > 0
        } else {
            context.contentResolver.delete(uri, null, null) > 0
        }
    } catch (e: RuntimeException) {
        Log.w("VibePhotos", "Could not delete a picture", e)
        false
    }
}

/** Which of [items] are not where they should be by now. Android does not say so when it skips one. */
@RequiresApi(Build.VERSION_CODES.R)
suspend fun notMoved(context: Context, items: List<MediaItem>, toTrash: Boolean): List<MediaItem> = withContext(Dispatchers.IO) {
    val evenThen = Bundle().apply { putInt(MediaStore.QUERY_ARG_MATCH_TRASHED, MediaStore.MATCH_INCLUDE) }
    items.filter { item ->
        context.contentResolver.query(item.uri, arrayOf(MediaColumns.IS_TRASHED), evenThen, null)?.use {
            it.moveToFirst() && (it.getInt(0) == 1) != toTrash
        } ?: false
    }
}
