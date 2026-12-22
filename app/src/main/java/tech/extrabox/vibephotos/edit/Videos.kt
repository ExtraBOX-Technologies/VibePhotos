package tech.extrabox.vibephotos.edit

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaCodec
import android.media.MediaMetadataRetriever
import android.media.MediaMuxer
import android.net.Uri
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.Metadata
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.Clock
import androidx.media3.common.util.ExperimentalApi
import androidx.media3.common.util.MediaFormatUtil
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.ScaleAndRotateTransformation
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.muxer.BufferInfo
import androidx.media3.muxer.Muxer
import androidx.media3.muxer.MuxerException
import androidx.media3.transformer.Codec
import androidx.media3.transformer.Composition
import androidx.media3.transformer.DefaultAssetLoaderFactory
import androidx.media3.transformer.DefaultDecoderFactory
import androidx.media3.transformer.DefaultEncoderFactory
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.InAppMp4Muxer
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import androidx.media3.transformer.VideoEncoderSettings
import com.google.common.collect.ImmutableList
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext

/** A video opened for editing. */
class Video(
    val uri: Uri,
    val name: String?,
    /** In milliseconds. */
    val length: Long,
    /** Width over height, the way it is shown. */
    val shape: Float,
    val bitrate: Int,
    /** WebM is written as WebM. The rest, relatives of MP4 mostly, become MP4 with the video inside as it was. */
    val isWebM: Boolean,
)

/** Opens videos for editing and writes the results. */
class Videos(private val context: Context, private val files: EditedFiles) {
    /** Blocks. */
    fun open(uri: Uri): Video = read(files.withLocation(uri)) { reader ->
        fun number(key: Int) = reader.extractMetadata(key)?.toLongOrNull()
        val length = number(MediaMetadataRetriever.METADATA_KEY_DURATION)
        val width = number(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)
        val height = number(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)
        if (length == null || length <= 0 || width == null || height == null || width * height <= 0) {
            throw IOException("Not a video")
        }
        val sideways = (number(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION) ?: 0) % 180 != 0L
        Video(
            uri = uri,
            name = context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { if (it.moveToFirst()) it.getString(0) else null },
            length = length,
            shape = if (sideways) height.toFloat() / width else width.toFloat() / height,
            bitrate = number(MediaMetadataRetriever.METADATA_KEY_BITRATE)?.toInt() ?: 0,
            isWebM = context.contentResolver.getType(uri) == WEBM,
        )
    }

    /** Hands [count] small pictures from along the video to [onFrame], in order. Blocks. */
    fun frames(video: Video, count: Int, height: Int, onFrame: (Bitmap?) -> Unit) = read(video.uri) { reader ->
        val width = (height * video.shape).toInt().coerceAtLeast(1)
        repeat(count) {
            val time = video.length * 1000 * (2 * it + 1) / (2 * count)
            onFrame(reader.getScaledFrameAtTime(time, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, width, height))
        }
    }

    private fun <T> read(uri: Uri, block: (MediaMetadataRetriever) -> T): T {
        val reader = MediaMetadataRetriever()
        try {
            reader.setDataSource(context, uri)
            return block(reader)
        } catch (e: IllegalArgumentException) {
            throw IOException("Could not read the video", e)
        } catch (e: IllegalStateException) {
            throw IOException("Could not read the video", e)
        } catch (e: RuntimeException) {
            // What setDataSource throws for a file that is not a video.
            if (e is SecurityException) throw e
            throw IOException("Could not read the video", e)
        } finally {
            reader.release()
        }
    }

    /** Turns the original itself. False if its kind of file does not say which way is up. Blocks. */
    fun turn(video: Video, clip: Clip) = !video.isWebM && files.turn(video.uri, clip.turns)

    /**
     * Writes the edited video to a file of our own, reporting how much is done from 0 to 1. Turning and
     * cutting the end copy the video as it is. Cutting the start has to make new frames up to the next
     * complete one, or everywhere if this phone's encoder does not match the one that recorded it.
     */
    @OptIn(UnstableApi::class, ExperimentalApi::class)
    suspend fun export(video: Video, clip: Clip, onProgress: (Float) -> Unit): Edited {
        if (clip.onlyTurned(video.length) && !video.isWebM) {
            // The very same file, whatever its kind, if it is one that says which way is up.
            val extension = video.name?.substringAfterLast('.', "")?.lowercase()?.ifEmpty { null } ?: "mp4"
            withContext(Dispatchers.IO) { files.turnedCopy(video.uri, video.name, extension, clip.turns) }?.let {
                return Edited(it, MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension) ?: MimeTypes.VIDEO_MP4)
            }
        }
        val target = withContext(Dispatchers.IO) { files.create(video.name, if (video.isWebM) "webm" else "mp4") }
        val source = MediaItem.Builder().setUri(files.withLocation(video.uri))
        val cut = MediaItem.ClippingConfiguration.Builder()
        if (clip.start > 0) cut.setStartPositionMs(clip.start)
        if (clip.end < video.length) cut.setEndPositionMs(clip.end)
        source.setClippingConfiguration(cut.build())
        val item = EditedMediaItem.Builder(source.build())
        if (clip.turns != 0) {
            // Counted the other way round, and only from 0 to 360, or it would encode the whole video.
            val turn = ScaleAndRotateTransformation.Builder().setRotationDegrees(360f - 90f * clip.turns).build()
            item.setEffects(Effects(emptyList(), listOf(turn)))
        }
        try {
            withContext(Dispatchers.Main) {
                val write: suspend (Boolean) -> Unit = { software ->
                    run(item.build(), video, clip, target, software, onProgress)
                }
                try {
                    write(false)
                } catch (e: Unwritten) {
                    // Some video chips give up on perfectly good files. The processor manages, more slowly.
                    if (!e.decoder) throw e
                    write(true)
                }
            }
        } catch (e: Throwable) {
            target.parentFile?.deleteRecursively()
            throw e
        }
        return Edited(target, if (video.isWebM) WEBM else MimeTypes.VIDEO_MP4)
    }

    @OptIn(UnstableApi::class, ExperimentalApi::class)
    private suspend fun run(
        item: EditedMediaItem,
        video: Video,
        clip: Clip,
        target: File,
        software: Boolean,
        onProgress: (Float) -> Unit,
    ) = coroutineScope {
        val decoders = DefaultDecoderFactory.Builder(context)
            .setMediaCodecSelector(if (software) MediaCodecSelector.PREFER_SOFTWARE else MediaCodecSelector.DEFAULT)
            .setEnableDecoderFallback(true)
            .build()
        val transformer = Transformer.Builder(context)
            .setAssetLoaderFactory(DefaultAssetLoaderFactory(context, decoders, Clock.DEFAULT, null))
            .setMuxerFactory(if (video.isWebM) WebMFiles else InAppMp4Muxer.Factory())
            // WebM has no way to say which way is up, so there the picture itself has to be turned.
            .setEncoderFactory(SameQuality(context, video.bitrate, always = video.isWebM && clip.turns != 0))
            .setPortraitEncodingEnabled(video.isWebM)
            .experimentalSetTrimOptimizationEnabled(clip.start > 0)
            .build()
        val progress = launch {
            val holder = ProgressHolder()
            while (true) {
                delay(100)
                if (transformer.getProgress(holder) == Transformer.PROGRESS_STATE_AVAILABLE) onProgress(holder.progress / 100f)
            }
        }
        try {
            suspendCancellableCoroutine { waiting ->
                transformer.addListener(object : Transformer.Listener {
                    override fun onCompleted(composition: Composition, exportResult: ExportResult) = waiting.resume(Unit)

                    override fun onError(
                        composition: Composition,
                        exportResult: ExportResult,
                        exportException: ExportException,
                    ) = waiting.resumeWithException(Unwritten(exportException))
                })
                // Like everything else about it, this happens on the main thread.
                waiting.invokeOnCancellation { transformer.cancel() }
                transformer.start(item, target.path)
            }
        } finally {
            progress.cancel()
        }
    }
}

@OptIn(UnstableApi::class)
private class Unwritten(cause: ExportException) : IOException(cause.errorCodeName, cause) {
    val decoder = cause.errorCode == ExportException.ERROR_CODE_DECODER_INIT_FAILED ||
        cause.errorCode == ExportException.ERROR_CODE_DECODING_FAILED
}

/** Gives re-encoded parts as many bits as the original had. The usual choice is about half of what phones record. */
@OptIn(UnstableApi::class)
private class SameQuality(context: Context, bitrate: Int, private val always: Boolean) : Codec.EncoderFactory {
    private val encoders = DefaultEncoderFactory.Builder(context)
        .setRequestedVideoEncoderSettings(
            VideoEncoderSettings.Builder().setBitrate(if (bitrate > 0) bitrate else Format.NO_VALUE).build(),
        )
        .build()

    override fun createForAudioEncoding(format: Format, logSessionId: android.media.metrics.LogSessionId?) =
        encoders.createForAudioEncoding(format, logSessionId)

    override fun createForVideoEncoding(format: Format, logSessionId: android.media.metrics.LogSessionId?) =
        encoders.createForVideoEncoding(format, logSessionId)

    // Having a preference is no reason to encode what could be copied.
    override fun videoNeedsEncoding() = always
}

@OptIn(UnstableApi::class)
private object WebMFiles : Muxer.Factory {
    override fun create(path: String): Muxer = WebMFile(path)

    override fun getSupportedSampleMimeTypes(trackType: Int): ImmutableList<String> = when (trackType) {
        C.TRACK_TYPE_VIDEO -> ImmutableList.of(MimeTypes.VIDEO_VP9, MimeTypes.VIDEO_VP8)
        C.TRACK_TYPE_AUDIO -> ImmutableList.of(MimeTypes.AUDIO_OPUS, MimeTypes.AUDIO_VORBIS)
        else -> ImmutableList.of()
    }
}

/** Android's own writer. The one in the library leaves out how many channels the sound has. */
@OptIn(UnstableApi::class)
private class WebMFile(path: String) : Muxer {
    private val muxer = MediaMuxer(path, MediaMuxer.OutputFormat.MUXER_OUTPUT_WEBM)
    private var started = false

    override fun addTrack(format: Format) = muxer.addTrack(MediaFormatUtil.createMediaFormatFromFormat(format))

    override fun writeSampleData(trackId: Int, byteBuffer: ByteBuffer, bufferInfo: BufferInfo) {
        // Sound from before the cut. MP4 can tell players to skip it, but WebM has to do without.
        if (bufferInfo.presentationTimeUs < 0) return
        if (!started) muxer.start()
        started = true
        val info = MediaCodec.BufferInfo()
        info.set(byteBuffer.position(), bufferInfo.size, bufferInfo.presentationTimeUs, bufferInfo.flags)
        try {
            muxer.writeSampleData(trackId, byteBuffer, info)
        } catch (e: RuntimeException) {
            throw MuxerException("Could not write a part of the video", e)
        }
    }

    // There is no room for it in WebM.
    override fun addMetadataEntry(metadataEntry: Metadata.Entry) = Unit

    override fun close() {
        try {
            if (started) muxer.stop()
        } catch (e: IllegalStateException) {
            throw MuxerException("Could not finish the video", e)
        } finally {
            muxer.release()
        }
    }
}

private const val WEBM = "video/webm"
