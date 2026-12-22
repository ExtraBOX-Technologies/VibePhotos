package tech.extrabox.vibephotos.localsend

import java.io.Closeable
import java.io.IOException
import java.net.InetAddress
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** A request from another device to send us files. */
data class IncomingOffer(
    val sessionId: String,
    val sender: DeviceInfo,
    val address: InetAddress,
    /** Set only when the sender proved it holds this certificate, so it cannot be imitated. */
    val provenFingerprint: String?,
    val files: List<FileOffer>,
) {
    val totalBytes: Long get() = files.sumOf { it.size }
}

sealed interface ReceiveState {
    val offer: IncomingOffer?

    data object Idle : ReceiveState {
        override val offer = null
    }

    data class Asking(override val offer: IncomingOffer) : ReceiveState

    /** A piece of text sent as a message. It arrives whole, so there is nothing to accept. */
    data class Message(override val offer: IncomingOffer, val text: String) : ReceiveState

    data class Receiving(
        override val offer: IncomingOffer,
        val fileCount: Int,
        val filesDone: Int,
        val bytesDone: Long,
        val bytesTotal: Long,
    ) : ReceiveState

    data class Finished(
        override val offer: IncomingOffer,
        val saved: List<SavedFile>,
        val failed: Int,
        val cancelled: Boolean,
    ) : ReceiveState
}

/** What the server needs to know about the app around it. */
interface ReceiveHost {
    val info: DeviceInfo

    /** A PIN senders have to enter, or null. */
    val pin: String?

    fun acceptsWithoutAsking(provenFingerprint: String): Boolean

    /** Throws if the file cannot be stored, for example because the phone is full. */
    fun open(offer: IncomingOffer, file: FileOffer): FileSink

    fun onPeerRegistered(info: DeviceInfo, address: InetAddress)

    /** The device we are sending to called its transfer [sessionId] off. */
    fun onReceiverCancelled(address: InetAddress, sessionId: String)
}

/** The receiving half of LocalSend. Handles one transfer at a time, as the protocol expects. */
class ReceiveServer(
    identity: Identity,
    port: Int,
    private val host: ReceiveHost,
    private val clock: () -> Long = System::currentTimeMillis,
) : Closeable {
    private val mutableState = MutableStateFlow<ReceiveState>(ReceiveState.Idle)
    val state: StateFlow<ReceiveState> = mutableState.asStateFlow()

    private val lock = Any()
    private var pending: Pending? = null
    private var session: Session? = null
    private val pinFailures = ConcurrentHashMap<InetAddress, PinFailures>()

    private val server = HttpServer(port, identity.serverContext, ::handle)
    val port: Int get() = server.port

    private class Pending(val offer: IncomingOffer) {
        /** The ids to accept; empty to decline. */
        val decision = CompletableFuture<Set<String>>()
    }

    private class Transfer(val file: FileOffer, val token: String) {
        var status = Status.Waiting
        var bytes = 0L
    }

    private enum class Status { Waiting, Running, Done, Failed }

    private class Session(val offer: IncomingOffer, val transfers: Map<String, Transfer>) {
        val saved = mutableListOf<SavedFile>()

        @Volatile
        var closed = false

        @Volatile
        var lastActivity = 0L
        var lastPublished = 0L
    }

    private class PinFailures(var count: Int, var last: Long)

    fun accept(sessionId: String, fileIds: Set<String>) = decide(sessionId, fileIds)

    fun decline(sessionId: String) = decide(sessionId, emptySet())

    private fun decide(sessionId: String, fileIds: Set<String>) {
        synchronized(lock) { pending?.takeIf { it.offer.sessionId == sessionId } }
            ?.decision
            ?.complete(fileIds)
    }

    /** Stops the transfer under way. Files already complete are kept. */
    fun cancel() {
        synchronized(lock) { session?.let { end(it, cancelled = true) } }
    }

    /** Clears a finished transfer or a message once it has been seen, unless another has begun since. */
    fun dismiss(sessionId: String) {
        synchronized(lock) {
            val current = mutableState.value
            if (current.offer?.sessionId != sessionId) return
            if (current is ReceiveState.Finished || current is ReceiveState.Message) {
                mutableState.value = ReceiveState.Idle
            }
        }
    }

    private fun handle(request: HttpRequest): HttpResponse {
        return when (request.method to request.path) {
            "GET" to "$API/info", "GET" to "/api/localsend/v1/info" -> describe()
            "POST" to "$API/register" -> register(request)
            "POST" to "$API/prepare-upload" -> prepare(request)
            "POST" to "$API/upload" -> upload(request)
            "POST" to "$API/cancel" -> cancelled(request)
            else -> HttpResponse.json(404, """{"message":"Not found"}""")
        }
    }

    private fun describe(): HttpResponse {
        return HttpResponse.json(200, wire.encodeToString(DeviceInfo.serializer(), host.info))
    }

    private fun register(request: HttpRequest): HttpResponse {
        val info = wire.decodeFromString(DeviceInfo.serializer(), request.text(SMALL_BODY))
        // Only a device that proved its certificate may add itself to the list under that name.
        if (request.callerFingerprint.equals(info.fingerprint, ignoreCase = true)) {
            host.onPeerRegistered(info, request.remote)
        }
        return describe()
    }

    private fun prepare(request: HttpRequest): HttpResponse {
        checkPin(request)
        val body = wire.decodeFromString(PrepareUploadRequest.serializer(), request.text(LARGE_BODY))
        if (body.files.isEmpty()) throw HttpError(400, "No files provided")
        if (body.files.any { (id, file) -> id != file.id || file.size < 0 }) {
            throw HttpError(400, "Invalid file list")
        }
        val proven = request.callerFingerprint
        if (proven != null && !proven.equals(body.info.fingerprint, ignoreCase = true)) {
            throw HttpError(403, "Fingerprint does not match the certificate")
        }

        val offer = IncomingOffer(
            sessionId = UUID.randomUUID().toString(),
            sender = body.info,
            address = request.remote,
            provenFingerprint = proven?.uppercase(),
            files = body.files.values.toList(),
        )
        val waiting = Pending(offer)
        synchronized(lock) {
            // A sender that vanished mid-transfer must not block everyone else for good.
            session?.takeIf { clock() - it.lastActivity > STALLED_MS }?.let { end(it, cancelled = true) }
            if (pending != null || session != null) throw HttpError(409, "Blocked by another session")

            val message = offer.files.singleOrNull()
                ?.takeIf { it.fileType.startsWith("text/") }
                ?.preview
            if (message != null) {
                mutableState.value = ReceiveState.Message(offer, message)
                return HttpResponse.empty(204)
            }
            pending = waiting
            if (offer.provenFingerprint?.let(host::acceptsWithoutAsking) == true) {
                waiting.decision.complete(offer.files.mapTo(HashSet()) { it.id })
            } else {
                mutableState.value = ReceiveState.Asking(offer)
            }
        }

        val accepted = try {
            waiting.decision.get(DECISION_MINUTES, TimeUnit.MINUTES)
        } catch (_: TimeoutException) {
            emptySet()
        }
        synchronized(lock) {
            pending = null
            val chosen = offer.files.filter { it.id in accepted }
            if (chosen.isEmpty()) {
                mutableState.value = ReceiveState.Idle
                throw HttpError(403, "Rejected")
            }
            val transfers = chosen.associate { it.id to Transfer(it, UUID.randomUUID().toString()) }
            val started = Session(offer, transfers).apply { lastActivity = clock() }
            session = started
            publish(started, force = true)
            val answer = PrepareUploadResponse(offer.sessionId, transfers.mapValues { it.value.token })
            return HttpResponse.json(
                200,
                wire.encodeToString(PrepareUploadResponse.serializer(), answer),
            )
        }
    }

    private fun checkPin(request: HttpRequest) {
        val expected = host.pin?.takeIf { it.isNotEmpty() } ?: return
        val failures = pinFailures.getOrPut(request.remote) { PinFailures(0, 0) }
        synchronized(failures) {
            if (clock() - failures.last > PIN_LOCKOUT_MS) failures.count = 0
            if (failures.count >= MAX_PIN_ATTEMPTS) throw HttpError(429, "Too many attempts")
            val given = request.query["pin"] ?: throw HttpError(401, "PIN required")
            if (!MessageDigest.isEqual(given.toByteArray(), expected.toByteArray())) {
                failures.count++
                failures.last = clock()
                throw HttpError(401, "Invalid PIN")
            }
            failures.count = 0
        }
    }

    private fun upload(request: HttpRequest): HttpResponse {
        val sessionId = request.query["sessionId"]
        val fileId = request.query["fileId"]
        val token = request.query["token"]
        if (sessionId == null || fileId == null || token == null) {
            throw HttpError(400, "Missing parameters")
        }
        val (current, transfer) = synchronized(lock) {
            val current = session?.takeIf {
                it.offer.sessionId == sessionId && it.offer.address == request.remote
            }
            val transfer = current?.transfers?.get(fileId)?.takeIf {
                it.token == token && it.status == Status.Waiting
            }
            if (current == null || transfer == null) throw HttpError(403, "Invalid token")
            transfer.status = Status.Running
            current to transfer
        }

        var saved: SavedFile? = null
        try {
            saved = store(request, current, transfer)
            return HttpResponse.empty(200)
        } finally {
            synchronized(lock) {
                if (!current.closed) {
                    transfer.status = if (saved == null) Status.Failed else Status.Done
                    saved?.let { current.saved += it }
                    val finished = current.transfers.values.none {
                        it.status == Status.Waiting || it.status == Status.Running
                    }
                    if (finished) end(current, cancelled = false) else publish(current, force = true)
                }
            }
        }
    }

    private fun store(request: HttpRequest, current: Session, transfer: Transfer): SavedFile {
        val sink = try {
            host.open(current.offer, transfer.file)
        } catch (e: IOException) {
            throw HttpError(500, e.message ?: "Could not save the file")
        }
        var complete = false
        try {
            val digest = transfer.file.sha256?.let { MessageDigest.getInstance("SHA-256") }
            val buffer = ByteArray(BUFFER)
            sink.output.use { output ->
                while (true) {
                    val count = request.body.read(buffer)
                    if (count == -1) break
                    if (current.closed) throw HttpError(403, "Cancelled")
                    // The size was part of what the user agreed to.
                    if (transfer.bytes + count > transfer.file.size) {
                        throw HttpError(400, "More data than announced")
                    }
                    output.write(buffer, 0, count)
                    digest?.update(buffer, 0, count)
                    synchronized(lock) {
                        transfer.bytes += count
                        publish(current, force = false)
                    }
                }
            }
            if (transfer.bytes != transfer.file.size) throw HttpError(400, "File is incomplete")
            if (digest != null && !digest.digest().toHex().equals(transfer.file.sha256, true)) {
                throw HttpError(422, "Checksum mismatch")
            }
            val saved = synchronized(lock) {
                if (current.closed) throw HttpError(403, "Cancelled")
                sink.commit()
            }
            complete = true
            return saved
        } finally {
            if (!complete) sink.abort()
        }
    }

    private fun cancelled(request: HttpRequest): HttpResponse {
        val sessionId = request.query["sessionId"]
        synchronized(lock) {
            val waiting = pending
            val current = session
            if (waiting != null && waiting.offer.address == request.remote &&
                (sessionId == null || sessionId == waiting.offer.sessionId)
            ) {
                waiting.decision.complete(emptySet())
                return HttpResponse.empty(200)
            }
            if (current != null && current.offer.address == request.remote &&
                sessionId == current.offer.sessionId
            ) {
                end(current, cancelled = true)
                return HttpResponse.empty(200)
            }
        }
        if (sessionId != null) host.onReceiverCancelled(request.remote, sessionId)
        return HttpResponse.empty(200)
    }

    /** Call with [lock] held. */
    private fun end(ending: Session, cancelled: Boolean) {
        ending.closed = true
        session = null
        mutableState.value = ReceiveState.Finished(
            offer = ending.offer,
            saved = ending.saved.toList(),
            failed = ending.transfers.size - ending.saved.size,
            cancelled = cancelled,
        )
    }

    /** Call with [lock] held. */
    private fun publish(current: Session, force: Boolean) {
        val now = clock()
        current.lastActivity = now
        if (current.closed || (!force && now - current.lastPublished < PUBLISH_MS)) return
        current.lastPublished = now
        mutableState.value = ReceiveState.Receiving(
            offer = current.offer,
            fileCount = current.transfers.size,
            filesDone = current.transfers.values.count { it.status == Status.Done },
            bytesDone = current.transfers.values.sumOf { it.bytes },
            bytesTotal = current.transfers.values.sumOf { it.file.size },
        )
    }

    override fun close() {
        synchronized(lock) {
            pending?.decision?.complete(emptySet())
            session?.let { end(it, cancelled = true) }
        }
        server.close()
    }

    private companion object {
        const val SMALL_BODY = 64 * 1024
        const val LARGE_BODY = 16 * 1024 * 1024
        const val BUFFER = 64 * 1024
        const val PUBLISH_MS = 100L
        const val STALLED_MS = 45_000L
        const val DECISION_MINUTES = 5L
        const val MAX_PIN_ATTEMPTS = 3
        const val PIN_LOCKOUT_MS = 5 * 60_000L
    }
}
