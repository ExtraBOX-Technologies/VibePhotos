package tech.extrabox.vibephotos.localsend

import java.io.IOException
import java.net.HttpURLConnection
import java.net.Inet6Address
import java.net.InetAddress
import java.net.URI
import java.net.URLEncoder
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLSocketFactory
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

sealed interface SendProgress {
    /** The other side has been asked and has not answered yet. */
    data object Waiting : SendProgress

    data class Sending(
        val fileCount: Int,
        val filesDone: Int,
        val bytesDone: Long,
        val bytesTotal: Long,
    ) : SendProgress
}

data class SendResult(val sent: Int, val skipped: Int)

enum class SendFailure {
    Declined,
    PinRequired,
    PinWrong,
    TooManyAttempts,
    Busy,
    Unreachable,
    WrongDevice,
    Interrupted,
}

class SendException(val reason: SendFailure, cause: Throwable? = null) :
    IOException(reason.name, cause)

/** The sending half of LocalSend. */
class Sender(private val identity: Identity, private val self: () -> DeviceInfo) {
    private val factories = ConcurrentHashMap<String, SSLSocketFactory>()

    private fun factory(fingerprint: String?): SSLSocketFactory {
        return factories.getOrPut(fingerprint.orEmpty()) {
            identity.sslContext(fingerprint).socketFactory
        }
    }

    private class ActiveSession(val address: InetAddress, val id: String, val cancel: () -> Unit)

    private val active = ConcurrentHashMap.newKeySet<ActiveSession>()

    /** Called when a receiving device says it no longer wants the transfer [sessionId]. */
    fun receiverCancelled(address: InetAddress, sessionId: String) {
        active.filter { it.address == address && it.id == sessionId }.forEach { it.cancel() }
    }

    suspend fun send(
        peer: Peer,
        files: List<OutgoingFile>,
        pin: String? = null,
        onProgress: (SendProgress) -> Unit = {},
    ): SendResult = withContext(Dispatchers.IO) {
        require(files.isNotEmpty())
        onProgress(SendProgress.Waiting)
        val offers = files.associate {
            it.id to FileOffer(
                id = it.id,
                fileName = it.name,
                size = it.size,
                fileType = it.mimeType,
                preview = it.preview,
                metadata = it.modified?.let { time -> FileMetadata(modified = time) },
            )
        }
        var sessionId: String? = null
        try {
            val answer = prepare(peer, offers, pin) ?: return@withContext SendResult(0, files.size)
            sessionId = answer.sessionId
            upload(peer, answer, files.filter { it.id in answer.files }, onProgress)
            SendResult(sent = answer.files.size, skipped = files.size - answer.files.size)
        } catch (e: Exception) {
            // Tell the other side, whether the user stopped us or the network did.
            val answered = e is SendException &&
                e.reason != SendFailure.Interrupted && e.reason != SendFailure.Unreachable
            if (!answered) withContext(NonCancellable) { cancel(peer, sessionId) }
            throw e
        }
    }

    private suspend fun prepare(
        peer: Peer,
        offers: Map<String, FileOffer>,
        pin: String?,
    ): PrepareUploadResponse? {
        val body = wire.encodeToString(
            PrepareUploadRequest.serializer(),
            PrepareUploadRequest(self(), offers),
        ).toByteArray()
        val query = if (pin == null) emptyMap() else mapOf("pin" to pin)
        return exchange(peer, "prepare-upload", query, DECISION_TIMEOUT_MS) { connection ->
            connection.setRequestProperty("Content-Type", "application/json")
            connection.setFixedLengthStreamingMode(body.size)
            connection.outputStream.use { it.write(body) }
            when (connection.responseCode) {
                200 -> connection.inputStream.use {
                    wire.decodeFromString(
                        PrepareUploadResponse.serializer(),
                        it.readBytes().toString(Charsets.UTF_8),
                    )
                }
                204 -> null
                401 -> throw SendException(
                    if (pin == null) SendFailure.PinRequired else SendFailure.PinWrong,
                )
                403 -> throw SendException(SendFailure.Declined)
                409 -> throw SendException(SendFailure.Busy)
                429 -> throw SendException(SendFailure.TooManyAttempts)
                else -> throw SendException(SendFailure.Interrupted)
            }
        }
    }

    private suspend fun upload(
        peer: Peer,
        answer: PrepareUploadResponse,
        files: List<OutgoingFile>,
        onProgress: (SendProgress) -> Unit,
    ) = coroutineScope {
        val uploads = this
        val session = ActiveSession(peer.address, answer.sessionId) {
            uploads.launch { throw SendException(SendFailure.Declined) }
        }
        active += session
        try {
            val total = files.sumOf { it.size }
            val bytes = AtomicLong()
            val done = AtomicInteger()
            val lastReport = AtomicLong()
            fun report(force: Boolean) {
                val now = System.nanoTime() / 1_000_000
                val last = lastReport.get()
                if (!force && (now - last < REPORT_MS || !lastReport.compareAndSet(last, now))) return
                onProgress(SendProgress.Sending(files.size, done.get(), bytes.get(), total))
            }
            report(force = true)
            val slots = Semaphore(PARALLEL)
            files.map { file ->
                async {
                    slots.withPermit {
                        uploadOne(peer, answer, file) {
                            bytes.addAndGet(it.toLong())
                            report(force = false)
                        }
                        done.incrementAndGet()
                        report(force = true)
                    }
                }
            }.awaitAll()
        } finally {
            active -= session
        }
    }

    private suspend fun uploadOne(
        peer: Peer,
        answer: PrepareUploadResponse,
        file: OutgoingFile,
        onBytes: (Int) -> Unit,
    ) {
        val query = mapOf(
            "sessionId" to answer.sessionId,
            "fileId" to file.id,
            "token" to answer.files.getValue(file.id),
        )
        exchange(peer, "upload", query, UPLOAD_TIMEOUT_MS) { connection ->
            connection.setRequestProperty("Content-Type", file.mimeType)
            connection.setFixedLengthStreamingMode(file.size)
            file.open().use { input ->
                connection.outputStream.use { output ->
                    val buffer = ByteArray(BUFFER)
                    while (true) {
                        val count = input.read(buffer)
                        if (count == -1) break
                        output.write(buffer, 0, count)
                        onBytes(count)
                    }
                }
            }
            if (connection.responseCode !in 200..299) throw SendException(SendFailure.Interrupted)
            connection.inputStream.use { it.readBytes() }
        }
    }

    private suspend fun cancel(peer: Peer, sessionId: String?) {
        val query = if (sessionId == null) emptyMap() else mapOf("sessionId" to sessionId)
        try {
            exchange(peer, "cancel", query, SHORT_TIMEOUT_MS) { connection ->
                connection.setFixedLengthStreamingMode(0)
                connection.outputStream.close()
                connection.responseCode
            }
        } catch (_: IOException) {
            // It is unreachable or already knows.
        }
    }

    /** Calls off a transfer this device is receiving from [sender]. */
    suspend fun cancelIncoming(offer: IncomingOffer) = withContext(Dispatchers.IO) {
        cancel(offer.sender.toPeer(offer.address, offer.provenFingerprint), offer.sessionId)
    }

    /**
     * Introduces us to whatever answers at [address] and returns who it is. The fingerprint comes
     * from the certificate in use, not from what the device says about itself.
     */
    suspend fun probe(
        address: InetAddress,
        port: Int,
        https: Boolean = true,
        fingerprint: String? = null,
        connectTimeoutMs: Int = SHORT_TIMEOUT_MS,
    ): Peer = withContext(Dispatchers.IO) {
        val target = Peer(fingerprint.orEmpty(), "", address, port, https, null, null, 0)
        val body = wire.encodeToString(DeviceInfo.serializer(), self()).toByteArray()
        exchange(target, "register", emptyMap(), SHORT_TIMEOUT_MS, connectTimeoutMs) { connection ->
            connection.setRequestProperty("Content-Type", "application/json")
            connection.setFixedLengthStreamingMode(body.size)
            connection.outputStream.use { it.write(body) }
            if (connection.responseCode != 200) throw SendException(SendFailure.Unreachable)
            val proven = (connection as? HttpsURLConnection)
                ?.serverCertificates
                ?.firstOrNull()
                ?.let { (it as java.security.cert.X509Certificate).fingerprint() }
            connection.inputStream.use {
                wire.decodeFromString(
                    DeviceInfo.serializer(),
                    it.readBytes().toString(Charsets.UTF_8),
                )
            }
                .copy(port = port, protocol = if (https) "https" else "http")
                .toPeer(address, proven)
        }
    }

    private suspend fun <T> exchange(
        peer: Peer,
        route: String,
        query: Map<String, String>,
        readTimeoutMs: Int,
        connectTimeoutMs: Int = CONNECT_TIMEOUT_MS,
        block: (HttpURLConnection) -> T,
    ): T = coroutineScope {
        if (!peer.address.isLocal()) throw SendException(SendFailure.Unreachable)
        val connection = open(peer, route, query)
        connection.connectTimeout = connectTimeoutMs
        connection.readTimeout = readTimeoutMs
        connection.requestMethod = "POST"
        connection.doOutput = true
        connection.useCaches = false
        connection.instanceFollowRedirects = false
        // Blocking socket calls ignore coroutine cancellation, so closing the connection from the
        // side is what makes Cancel take effect at once.
        val finished = AtomicBoolean()
        val watcher = launch(Dispatchers.Default, CoroutineStart.UNDISPATCHED) {
            try {
                awaitCancellation()
            } finally {
                if (!finished.get()) connection.disconnect()
            }
        }
        try {
            block(connection).also { finished.set(true) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: SendException) {
            finished.set(true)
            throw e
        } catch (e: IOException) {
            coroutineContext.ensureActive()
            throw SendException(e.toFailure(route), e)
        } finally {
            watcher.cancel()
        }
    }

    private fun open(peer: Peer, route: String, query: Map<String, String>): HttpURLConnection {
        val scheme = if (peer.https) "https" else "http"
        val address = peer.address.hostAddress.orEmpty()
        val host = if (peer.address is Inet6Address) "[${address.replace("%", "%25")}]" else address
        val suffix = query.entries.joinToString("&") { (name, value) ->
            "$name=${URLEncoder.encode(value, "UTF-8")}"
        }
        val url = URI("$scheme://$host:${peer.port}$API/$route${if (suffix.isEmpty()) "" else "?$suffix"}")
        val connection = url.toURL().openConnection(java.net.Proxy.NO_PROXY) as HttpURLConnection
        if (connection is HttpsURLConnection) {
            connection.sslSocketFactory = factory(peer.fingerprint.ifEmpty { null })
            // Devices are addressed by number and carry no host name. The fingerprint check inside
            // the handshake is what identifies them.
            connection.setHostnameVerifier { _, _ -> true }
        }
        return connection
    }

    private fun IOException.toFailure(route: String): SendFailure {
        val causes = generateSequence<Throwable>(this) { it.cause }
        return when {
            causes.any { it is WrongDeviceException } -> SendFailure.WrongDevice
            route == "upload" -> SendFailure.Interrupted
            else -> SendFailure.Unreachable
        }
    }

    private companion object {
        const val PARALLEL = 3
        const val BUFFER = 64 * 1024
        const val REPORT_MS = 100L
        const val CONNECT_TIMEOUT_MS = 5_000
        const val SHORT_TIMEOUT_MS = 3_000
        const val UPLOAD_TIMEOUT_MS = 60_000
        const val DECISION_TIMEOUT_MS = 6 * 60_000
    }
}

internal fun DeviceInfo.toPeer(address: InetAddress, provenFingerprint: String?): Peer {
    return Peer(
        fingerprint = (provenFingerprint ?: fingerprint).uppercase(),
        alias = alias.filterNot { it.isISOControl() }.take(60).ifBlank { "Unknown device" },
        address = address,
        port = port.takeIf { it in 1..65535 } ?: DEFAULT_PORT,
        https = !protocol.equals("http", ignoreCase = true),
        deviceType = deviceType,
        deviceModel = deviceModel?.filterNot { it.isISOControl() }?.take(60),
        lastSeen = System.currentTimeMillis(),
    )
}
