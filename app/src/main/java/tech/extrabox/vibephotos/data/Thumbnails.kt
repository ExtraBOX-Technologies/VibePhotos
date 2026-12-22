package tech.extrabox.vibephotos.data

import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.CancellationSignal
import android.util.Size
import coil3.ImageLoader
import coil3.asImage
import coil3.decode.DataSource
import coil3.fetch.FetchResult
import coil3.fetch.Fetcher
import coil3.fetch.ImageFetchResult
import coil3.key.Keyer
import coil3.request.Options
import java.io.IOException
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext

/** The small version of a photo or video, which the system makes once and keeps. */
data class Thumbnail(val uri: Uri, val version: Long, val pixels: Int = GRID) {
    val key: String get() = "$uri#$version@$pixels"

    companion object {
        const val GRID = 320
        const val COVER = 640
    }
}

fun MediaItem.thumbnail(pixels: Int = Thumbnail.GRID) = Thumbnail(uri, version, pixels)

class ThumbnailKeyer : Keyer<Thumbnail> {
    override fun key(data: Thumbnail, options: Options): String = data.key
}

class ThumbnailFetcher(private val data: Thumbnail, private val options: Options) : Fetcher {
    override suspend fun fetch(): FetchResult = withContext(Dispatchers.IO) {
        val signal = CancellationSignal()
        val bitmap = suspendCancellableCoroutine { continuation ->
            // Tiles that were scrolled past stop being decoded.
            continuation.invokeOnCancellation { signal.cancel() }
            val result = runCatching {
                val resolver = options.context.contentResolver
                try {
                    resolver.loadThumbnail(data.uri, Size(data.pixels, data.pixels), signal)
                } catch (e: IOException) {
                    // Only the media library makes small pictures of videos. For any other app's, we do.
                    if (resolver.getType(data.uri)?.startsWith("video/") != true) throw e
                    firstFrame() ?: throw e
                }
            }
            if (signal.isCanceled) {
                continuation.cancel(CancellationException())
            } else {
                continuation.resumeWith(result)
            }
        }
        ImageFetchResult(bitmap.asImage(), isSampled = true, dataSource = DataSource.DISK)
    }

    private fun firstFrame(): Bitmap? {
        val reader = MediaMetadataRetriever()
        return try {
            reader.setDataSource(options.context, data.uri)
            reader.getScaledFrameAtTime(0, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, data.pixels, data.pixels)
        } catch (e: RuntimeException) {
            throw IOException("Not a video", e)
        } finally {
            reader.release()
        }
    }

    class Factory : Fetcher.Factory<Thumbnail> {
        override fun create(data: Thumbnail, options: Options, imageLoader: ImageLoader) =
            ThumbnailFetcher(data, options)
    }
}
