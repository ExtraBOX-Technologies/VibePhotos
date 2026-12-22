package tech.extrabox.vibephotos.edit

import android.content.ContentResolver
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ColorSpace
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
import androidx.exifinterface.media.ExifInterface
import androidx.heifwriter.AvifWriter
import androidx.heifwriter.HeifWriter
import java.io.File
import java.io.IOException
import kotlin.math.max

/** An edited copy in a file of our own. */
class Edited(val file: File, val mimeType: String)

/** The ways a picture can be written. */
enum class PictureFormat(val mimeType: String, val extension: String) {
    Jpeg("image/jpeg", "jpg"),
    Png("image/png", "png"),
    WebP("image/webp", "webp"),
    Heic("image/heic", "heic"),
    Avif("image/avif", "avif"),
    ;

    companion object {
        /** A copy is written the way the original was. What Android can only read becomes PNG, which loses nothing. */
        fun of(type: String?) = when (type) {
            null, "image/jpeg", "image/jpg" -> Jpeg
            "image/webp" -> WebP
            "image/heic", "image/heif" -> Heic
            "image/avif" -> Avif
            else -> Png
        }
    }
}

/** A picture opened for editing. [preview] may be smaller than the [width] by [height] original. */
class Picture(
    val uri: Uri,
    val preview: Bitmap,
    val width: Int,
    val height: Int,
    val name: String?,
    val type: String,
) {
    val area get() = Area(0f, 0f, width.toFloat(), height.toFloat())
}

/** Opens pictures for editing and writes the results. Every call blocks. */
class Pictures(private val resolver: ContentResolver, private val files: EditedFiles) {

    fun open(uri: Uri): Picture {
        var width = 0
        var height = 0
        val preview = ImageDecoder.decodeBitmap(ImageDecoder.createSource(resolver, uri)) { decoder, info, _ ->
            width = info.size.width
            height = info.size.height
            val shrink = max(width, height) / MAX_PREVIEW.toFloat()
            if (shrink > 1) {
                decoder.setTargetSize((width / shrink).toInt().coerceAtLeast(1), (height / shrink).toInt().coerceAtLeast(1))
            }
        }
        val name = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { if (it.moveToFirst()) it.getString(0) else null }
        return Picture(uri, preview, width, height, name, resolver.getType(uri) ?: "image/jpeg")
    }

    /** Writes the edited picture at full size, in the format of the original wherever this phone can. */
    fun render(picture: Picture, edits: Edits): Edited {
        val format = PictureFormat.of(picture.type)
        if (edits.onlyTurned) {
            files.turnedCopy(picture.uri, picture.name, format.extension, edits.turns)?.let { return Edited(it, format.mimeType) }
            if (format == PictureFormat.Jpeg) turned(picture, edits.turns)?.let { return it }
        }
        val bitmap = draw(picture, edits, format)
        try {
            val details = details(picture.uri)
            if (format == PictureFormat.Heic || format == PictureFormat.Avif) {
                encoded(picture, bitmap, format, details)?.let { return it }
                return compressed(picture, bitmap, PictureFormat.Png, details)
            }
            return compressed(picture, bitmap, format, details)
        } finally {
            bitmap.recycle()
        }
    }

    /** Copies a JPEG as it is and notes which way is up, as cameras do. Compressing it again would cost quality. */
    private fun turned(picture: Picture, turns: Int): Edited? {
        val target = files.create(picture.name, PictureFormat.Jpeg.extension)
        val input = resolver.openInputStream(files.withLocation(picture.uri)) ?: throw IOException("Could not read the picture")
        input.use { target.outputStream().use(it::copyTo) }
        return try {
            ExifInterface(target).run {
                turn(turns)
                saveAttributes()
            }
            Edited(target, PictureFormat.Jpeg.mimeType)
        } catch (_: IOException) {
            // Not really a JPEG, whatever it was called.
            target.delete()
            null
        }
    }

    /** Turns the original itself. False if its kind of file cannot be turned without losing anything. */
    fun turn(picture: Picture, edits: Edits): Boolean {
        if (files.turn(picture.uri, edits.turns)) return true
        // These are written without loss, so they can be drawn again.
        if (picture.type != PictureFormat.Png.mimeType && picture.type != PictureFormat.WebP.mimeType) return false
        files.replace(picture.uri, render(picture, edits).file)
        return true
    }

    private fun draw(picture: Picture, edits: Edits, format: PictureFormat): Bitmap {
        val kept = whole(edits.crop ?: picture.area).apply { intersect(0, 0, picture.width, picture.height) }
        val bitmap = ImageDecoder.decodeBitmap(ImageDecoder.createSource(resolver, picture.uri)) { decoder, _, _ ->
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            decoder.isMutableRequired = true
            decoder.crop = kept
            // These writers have no way to say that the colours are anything else.
            if (format == PictureFormat.Heic || format == PictureFormat.Avif) {
                decoder.setTargetColorSpace(ColorSpace.get(ColorSpace.Named.SRGB))
            }
        }
        val canvas = Canvas(bitmap)
        canvas.translate(-kept.left.toFloat(), -kept.top.toFloat())
        val painter = MarkPainter()
        edits.marks.forEach { painter.draw(canvas, it) }
        if (edits.turns == 0) return bitmap
        val turn = Matrix().apply { postRotate(90f * edits.turns) }
        return Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, turn, false).also {
            if (it !== bitmap) bitmap.recycle()
        }
    }

    private fun compressed(picture: Picture, bitmap: Bitmap, format: PictureFormat, details: Map<String, String>): Edited {
        val target = files.create(picture.name, format.extension)
        val written = target.outputStream().use {
            when (format) {
                PictureFormat.Jpeg -> bitmap.compress(Bitmap.CompressFormat.JPEG, QUALITY, it)
                PictureFormat.WebP -> bitmap.compress(LOSSLESS_WEBP, 100, it)
                else -> bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)
            }
        }
        if (!written) throw IOException("Could not write the picture")
        try {
            describe(target, details)
        } catch (_: IOException) {
            // The picture itself is what matters.
        }
        return Edited(target, format.mimeType)
    }

    /** Uses the phone's video encoder, which is how these formats work. Null if it has none that fits. */
    private fun encoded(picture: Picture, bitmap: Bitmap, format: PictureFormat, details: Map<String, String>): Edited? {
        val target = files.create(picture.name, format.extension)
        // The size belongs to the details too. Left out, it would be that of the file they are taken from.
        val size = mapOf(
            ExifInterface.TAG_IMAGE_WIDTH to "${bitmap.width}",
            ExifInterface.TAG_IMAGE_LENGTH to "${bitmap.height}",
            ExifInterface.TAG_PIXEL_X_DIMENSION to "${bitmap.width}",
            ExifInterface.TAG_PIXEL_Y_DIMENSION to "${bitmap.height}",
        )
        val exif = if (details.isEmpty()) null else exifBlock(details + size)
        return try {
            if (format == PictureFormat.Heic) {
                HeifWriter.Builder(target.path, bitmap.width, bitmap.height, HeifWriter.INPUT_MODE_BITMAP)
                    .setQuality(QUALITY).build().use {
                        it.start()
                        it.addBitmap(bitmap)
                        if (exif != null) it.addExifData(0, exif, 0, exif.size)
                        it.stop(0)
                    }
            } else {
                AvifWriter.Builder(target.path, bitmap.width, bitmap.height, AvifWriter.INPUT_MODE_BITMAP)
                    .setQuality(QUALITY).build().use {
                        it.start()
                        it.addBitmap(bitmap)
                        if (exif != null) it.addExifData(0, exif, 0, exif.size)
                        it.stop(0)
                    }
            }
            Edited(target, format.mimeType)
        } catch (_: Exception) {
            // Encoders fail in many ways, and stopping is declared to throw any of them.
            target.delete()
            null
        }
    }

    /** When, how and where a photo was taken. Leaves out its embedded preview, which shows it unedited. */
    private fun details(from: Uri): Map<String, String> {
        return try {
            val original = resolver.openInputStream(files.withLocation(from))?.use(::ExifInterface) ?: return emptyMap()
            DETAILS.mapNotNull { tag -> original.getAttribute(tag)?.let { tag to it } }.toMap()
        } catch (_: IOException) {
            emptyMap()
        } catch (_: SecurityException) {
            // Another app may not have let us see the location.
            emptyMap()
        }
    }

    private fun describe(file: File, details: Map<String, String>) {
        if (details.isEmpty()) return
        ExifInterface(file).run {
            details.forEach(::setAttribute)
            saveAttributes()
        }
    }

    /** The details as a block of bytes, taken from a tiny JPEG made to hold them. */
    private fun exifBlock(details: Map<String, String>): ByteArray? {
        val carrier = files.create("details", "jpg")
        return try {
            val dot = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)
            carrier.outputStream().use { dot.compress(Bitmap.CompressFormat.JPEG, 100, it) }
            describe(carrier, details)
            exifIn(carrier.readBytes())
        } catch (_: IOException) {
            null
        } finally {
            carrier.parentFile?.deleteRecursively()
        }
    }

    private companion object {
        /** Large enough to look sharp, small enough for the graphics chip of an old phone. */
        const val MAX_PREVIEW = 4096

        /** Above this, files grow a lot and nothing more can be seen. */
        const val QUALITY = 98

        val LOSSLESS_WEBP = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Bitmap.CompressFormat.WEBP_LOSSLESS
        } else {
            // On Android 10, asking for the highest quality means the same.
            @Suppress("DEPRECATION")
            Bitmap.CompressFormat.WEBP
        }

        val DETAILS = listOf(
            ExifInterface.TAG_DATETIME,
            ExifInterface.TAG_DATETIME_ORIGINAL,
            ExifInterface.TAG_DATETIME_DIGITIZED,
            ExifInterface.TAG_OFFSET_TIME,
            ExifInterface.TAG_OFFSET_TIME_ORIGINAL,
            ExifInterface.TAG_OFFSET_TIME_DIGITIZED,
            ExifInterface.TAG_SUBSEC_TIME_ORIGINAL,
            ExifInterface.TAG_MAKE,
            ExifInterface.TAG_MODEL,
            ExifInterface.TAG_LENS_MODEL,
            ExifInterface.TAG_F_NUMBER,
            ExifInterface.TAG_EXPOSURE_TIME,
            ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY,
            ExifInterface.TAG_FOCAL_LENGTH,
            ExifInterface.TAG_FLASH,
            ExifInterface.TAG_GPS_LATITUDE,
            ExifInterface.TAG_GPS_LATITUDE_REF,
            ExifInterface.TAG_GPS_LONGITUDE,
            ExifInterface.TAG_GPS_LONGITUDE_REF,
            ExifInterface.TAG_GPS_ALTITUDE,
            ExifInterface.TAG_GPS_ALTITUDE_REF,
        )
    }
}

/** The Exif part of a [jpeg], starting with its name, or null if it has none. */
internal fun exifIn(jpeg: ByteArray): ByteArray? {
    fun byte(at: Int) = jpeg[at].toInt() and 0xFF
    var at = 2
    while (at + 10 < jpeg.size && byte(at) == 0xFF) {
        val length = byte(at + 2) shl 8 or byte(at + 3)
        val start = at + 4
        val end = at + 2 + length
        val isExif = byte(at + 1) == 0xE1 && String(jpeg, start, 4, Charsets.US_ASCII) == "Exif"
        if (isExif && end <= jpeg.size) return jpeg.copyOfRange(start, end)
        at = end
    }
    return null
}
