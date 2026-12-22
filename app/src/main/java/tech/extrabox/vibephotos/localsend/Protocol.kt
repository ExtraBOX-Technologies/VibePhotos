package tech.extrabox.vibephotos.localsend

import java.io.InputStream
import java.io.OutputStream
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

const val DEFAULT_PORT = 53317
const val MULTICAST_GROUP = "224.0.0.167"
const val PROTOCOL_VERSION = "2.2"
const val API = "/api/localsend/v2"

internal val wire = Json {
    ignoreUnknownKeys = true
    explicitNulls = false
    encodeDefaults = true
    coerceInputValues = true
}

/** How a device describes itself, in announcements and in every request that carries an identity. */
@Serializable
data class DeviceInfo(
    val alias: String = "Unknown device",
    val version: String = PROTOCOL_VERSION,
    val deviceModel: String? = null,
    val deviceType: String? = null,
    val fingerprint: String = "",
    val port: Int = DEFAULT_PORT,
    val protocol: String = "https",
    val download: Boolean = false,
    val announce: Boolean? = null,
)

@Serializable
data class FileMetadata(val modified: String? = null, val accessed: String? = null)

@Serializable
data class FileOffer(
    val id: String,
    val fileName: String,
    val size: Long,
    val fileType: String = "application/octet-stream",
    val sha256: String? = null,
    val preview: String? = null,
    val metadata: FileMetadata? = null,
)

@Serializable
data class PrepareUploadRequest(val info: DeviceInfo, val files: Map<String, FileOffer>)

@Serializable
data class PrepareUploadResponse(val sessionId: String, val files: Map<String, String>)

@Serializable
internal data class ErrorBody(val message: String)

/** A device files can be sent to. */
data class Peer(
    val fingerprint: String,
    val alias: String,
    val address: InetAddress,
    val port: Int,
    val https: Boolean,
    val deviceType: String?,
    val deviceModel: String?,
    val lastSeen: Long,
)

/** Something to send. [size] must be the exact number of bytes [open] will produce. */
class OutgoingFile(
    val id: String,
    val name: String,
    val mimeType: String,
    val size: Long,
    val modified: String? = null,
    /** Set to send this as a message: the text itself, which the other side shows right away. */
    val preview: String? = null,
    val open: () -> InputStream,
)

/** Where one received file is written. Exactly one of [commit] and [abort] is called. */
interface FileSink {
    val output: OutputStream

    fun commit(): SavedFile

    fun abort()
}

data class SavedFile(val name: String, val mimeType: String, val location: String)

/**
 * Whether an address belongs to a network the phone is directly on. VibePhotos holds the internet
 * permission only because Android has no smaller one for sockets, so everything it opens or accepts
 * goes through this check. 100.64.0.0/10 is included for private overlay networks.
 */
fun InetAddress.isLocal(): Boolean {
    if (isLoopbackAddress || isSiteLocalAddress || isLinkLocalAddress) return true
    val bytes = address
    return when (this) {
        is Inet4Address -> {
            bytes[0].toInt() and 0xFF == 100 && bytes[1].toInt() and 0xC0 == 64
        }
        is Inet6Address -> bytes[0].toInt() and 0xFE == 0xFC
        else -> false
    }
}

/** The last path segment of a name chosen by someone else, made safe to use as a file name. */
fun safeFileName(name: String): String {
    val cleaned = name
        .substringAfterLast('/')
        .substringAfterLast('\\')
        .filterNot { it.isISOControl() || it in ":*?\"<>|" }
        .trim()
        .trimStart('.')
    if (cleaned.length <= MAX_NAME_LENGTH) return cleaned.ifEmpty { "file" }
    val extension = cleaned.substringAfterLast('.', "").take(MAX_EXTENSION_LENGTH)
    return if (extension.isEmpty()) {
        cleaned.take(MAX_NAME_LENGTH)
    } else {
        cleaned.take(MAX_NAME_LENGTH - extension.length - 1) + "." + extension
    }
}

private const val MAX_NAME_LENGTH = 120
private const val MAX_EXTENSION_LENGTH = 10
