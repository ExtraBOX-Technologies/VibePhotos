package tech.extrabox.vibephotos.localsend

import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.Closeable
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.security.cert.X509Certificate
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Semaphore
import java.util.concurrent.SynchronousQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLPeerUnverifiedException
import javax.net.ssl.SSLSocket

class HttpRequest(
    val method: String,
    val path: String,
    val query: Map<String, String>,
    val headers: Map<String, String>,
    val body: InputStream,
    val remote: InetAddress,
    /** Fingerprint of the certificate the caller proved it holds, or null if it showed none. */
    val callerFingerprint: String?,
) {
    fun text(limit: Int): String {
        val bytes = body.readAtMost(limit + 1)
        if (bytes.size > limit) throw HttpError(413, "Too large")
        return bytes.toString(Charsets.UTF_8)
    }
}

class HttpResponse(
    val status: Int,
    val contentType: String? = null,
    /** Length of what [write] produces, or null to stream it in chunks. */
    val length: Long? = 0,
    val headers: Map<String, String> = emptyMap(),
    val write: (OutputStream) -> Unit = {},
) {
    companion object {
        fun empty(status: Int) = HttpResponse(status)

        fun bytes(status: Int, contentType: String, content: ByteArray) =
            HttpResponse(status, contentType, content.size.toLong()) { it.write(content) }

        fun json(status: Int, content: String) =
            bytes(status, "application/json", content.toByteArray())
    }
}

class HttpError(val status: Int, override val message: String) : IOException(message)

/**
 * A small HTTP/1.1 server for the local network: one thread per connection, request bodies and
 * responses streamed. It only answers callers on a local address.
 */
class HttpServer(
    preferredPort: Int,
    private val tls: SSLContext?,
    private val handler: (HttpRequest) -> HttpResponse,
) : Closeable {
    private val socket: ServerSocket = bind(preferredPort)
    private val open = ConcurrentHashMap.newKeySet<Socket>()
    private val slots = Semaphore(MAX_CONNECTIONS)
    private val workers = ThreadPoolExecutor(
        0,
        MAX_CONNECTIONS,
        10,
        TimeUnit.SECONDS,
        SynchronousQueue(),
    )

    val port: Int = socket.localPort

    init {
        Thread(::acceptLoop, "http-accept-$port").apply { isDaemon = true }.start()
    }

    /** Another LocalSend app may already hold the usual port, and ours is announced either way. */
    private fun bind(preferred: Int): ServerSocket {
        val candidates = if (preferred == 0) listOf(0) else (preferred..preferred + 5) + 0
        var failure: IOException? = null
        for (candidate in candidates) {
            val server = ServerSocket()
            try {
                server.reuseAddress = true
                server.bind(InetSocketAddress(candidate), BACKLOG)
                return server
            } catch (e: IOException) {
                server.close()
                failure = e
            }
        }
        throw failure ?: IOException("No free port")
    }

    private fun acceptLoop() {
        while (!socket.isClosed) {
            val client = try {
                socket.accept()
            } catch (_: IOException) {
                continue
            }
            if (!client.isFromLan() || !slots.tryAcquire()) {
                client.closeQuietly()
                continue
            }
            open += client
            try {
                workers.execute { serve(client) }
            } catch (_: java.util.concurrent.RejectedExecutionException) {
                finish(client)
            }
        }
    }

    private fun Socket.isFromLan(): Boolean {
        if (!inetAddress.isLocal()) return false
        val network = NetworkInterface.getByInetAddress(localAddress) ?: return false
        return !network.isMobileData()
    }

    private fun finish(client: Socket) {
        client.closeQuietly()
        if (open.remove(client)) slots.release()
    }

    private fun serve(raw: Socket) {
        try {
            raw.soTimeout = HANDSHAKE_TIMEOUT_MS
            raw.tcpNoDelay = true
            var caller: String? = null
            val client = if (tls == null) {
                raw
            } else {
                val secure = tls.socketFactory
                    .createSocket(raw, raw.inetAddress.hostAddress, raw.port, true) as SSLSocket
                secure.useClientMode = false
                secure.wantClientAuth = true
                secure.startHandshake()
                caller = try {
                    (secure.session.peerCertificates.firstOrNull() as? X509Certificate)?.fingerprint()
                } catch (_: SSLPeerUnverifiedException) {
                    null
                }
                secure
            }
            client.soTimeout = IDLE_TIMEOUT_MS
            val input = BufferedInputStream(client.getInputStream(), BUFFER)
            val output = BufferedOutputStream(client.getOutputStream(), BUFFER)
            while (!socket.isClosed && exchange(input, output, raw.inetAddress, caller)) {
                // Keep the connection for the next file.
            }
        } catch (_: IOException) {
            // The caller went away or spoke something other than HTTP. Nothing to answer.
        } finally {
            finish(raw)
        }
    }

    /** Handles one request. Returns whether the connection can carry another. */
    private fun exchange(
        input: InputStream,
        output: OutputStream,
        remote: InetAddress,
        caller: String?,
    ): Boolean {
        val requestLine = input.readLine(MAX_LINE) ?: return false
        val parts = requestLine.split(' ')
        if (parts.size != 3 || !parts[2].startsWith("HTTP/1.")) return false
        val headers = HashMap<String, String>()
        while (true) {
            val line = input.readLine(MAX_LINE) ?: return false
            if (line.isEmpty()) break
            if (headers.size >= MAX_HEADERS) return false
            headers[line.substringBefore(':').trim().lowercase()] = line.substringAfter(':').trim()
        }

        val chunked = headers["transfer-encoding"]?.contains("chunked", ignoreCase = true) == true
        val length = headers["content-length"]?.toLongOrNull() ?: 0L
        if (length < 0) return false
        val body = if (chunked) ChunkedInput(input) else FixedInput(input, length)
        if (headers["expect"].equals("100-continue", ignoreCase = true)) {
            output.write("HTTP/1.1 100 Continue\r\n\r\n".toByteArray())
            output.flush()
        }

        val target = parts[1]
        val request = HttpRequest(
            method = parts[0],
            path = target.substringBefore('?'),
            query = parseQuery(target.substringAfter('?', "")),
            headers = headers,
            body = body,
            remote = remote,
            callerFingerprint = caller,
        )
        val response = try {
            handler(request)
        } catch (e: HttpError) {
            HttpResponse.json(e.status, wire.encodeToString(ErrorBody.serializer(), ErrorBody(e.message)))
        } catch (_: kotlinx.serialization.SerializationException) {
            HttpResponse.json(400, """{"message":"Invalid body"}""")
        }

        // An upload refused half way leaves the rest of the file in the pipe. Reading a little keeps
        // the connection usable; reading a whole video to say no would not be worth it.
        val drained = body.drain(MAX_DRAIN)
        val keep = drained && !headers["connection"].equals("close", ignoreCase = true)
        write(response, output, headOnly = request.method == "HEAD", keep = keep)
        return keep
    }

    private fun write(response: HttpResponse, output: OutputStream, headOnly: Boolean, keep: Boolean) {
        val head = buildString {
            append("HTTP/1.1 ${response.status} ${reason(response.status)}\r\n")
            response.contentType?.let { append("Content-Type: $it\r\n") }
            if (response.length == null) {
                append("Transfer-Encoding: chunked\r\n")
            } else if (response.status != 204) {
                append("Content-Length: ${response.length}\r\n")
            }
            response.headers.forEach { (name, value) -> append("$name: $value\r\n") }
            append("Connection: ${if (keep) "keep-alive" else "close"}\r\n\r\n")
        }
        output.write(head.toByteArray())
        if (!headOnly && response.status != 204) {
            if (response.length == null) {
                ChunkedOutput(output).let {
                    response.write(it)
                    it.finish()
                }
            } else {
                response.write(output)
            }
        }
        output.flush()
    }

    override fun close() {
        socket.close()
        open.toList().forEach { it.closeQuietly() }
        workers.shutdown()
    }

    private companion object {
        const val MAX_CONNECTIONS = 48
        const val BACKLOG = 32
        const val HANDSHAKE_TIMEOUT_MS = 10_000
        const val IDLE_TIMEOUT_MS = 30_000
        const val BUFFER = 64 * 1024
        const val MAX_LINE = 8 * 1024
        const val MAX_HEADERS = 64
        const val MAX_DRAIN = 256 * 1024L

        fun reason(status: Int) = when (status) {
            200 -> "OK"
            204 -> "No Content"
            206 -> "Partial Content"
            400 -> "Bad Request"
            401 -> "Unauthorized"
            403 -> "Forbidden"
            404 -> "Not Found"
            405 -> "Method Not Allowed"
            409 -> "Conflict"
            413 -> "Content Too Large"
            422 -> "Unprocessable Content"
            429 -> "Too Many Requests"
            else -> "Error"
        }
    }
}

private fun parseQuery(query: String): Map<String, String> {
    if (query.isEmpty()) return emptyMap()
    return query.split('&').associate { pair ->
        fun decode(text: String) = try {
            URLDecoder.decode(text, "UTF-8")
        } catch (_: IllegalArgumentException) {
            throw HttpError(400, "Invalid query")
        }
        decode(pair.substringBefore('=')) to decode(pair.substringAfter('=', ""))
    }
}

internal fun Closeable.closeQuietly() {
    try {
        close()
    } catch (_: IOException) {
        // Already gone.
    }
}

private fun InputStream.readLine(limit: Int): String? {
    val line = StringBuilder()
    while (true) {
        val next = read()
        when {
            next == -1 -> return if (line.isEmpty()) null else throw EOFException()
            next == '\n'.code -> return line.removeSuffix("\r").toString()
            line.length >= limit -> throw IOException("Line too long")
            else -> line.append(next.toChar())
        }
    }
}

private fun InputStream.readAtMost(limit: Int): ByteArray {
    val out = java.io.ByteArrayOutputStream()
    val buffer = ByteArray(8 * 1024)
    while (out.size() < limit) {
        val count = read(buffer, 0, minOf(buffer.size, limit - out.size()))
        if (count == -1) break
        out.write(buffer, 0, count)
    }
    return out.toByteArray()
}

/** Reads up to [limit] more bytes and reports whether that reached the end. */
private fun InputStream.drain(limit: Long): Boolean {
    val buffer = ByteArray(8 * 1024)
    var left = limit
    while (left > 0) {
        val count = read(buffer)
        if (count == -1) return true
        left -= count
    }
    return false
}

private class FixedInput(private val source: InputStream, private var left: Long) : InputStream() {
    override fun read(): Int {
        if (left <= 0) return -1
        val value = source.read()
        if (value == -1) throw EOFException("Connection closed early")
        left--
        return value
    }

    override fun read(target: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (left <= 0) return -1
        val count = source.read(target, offset, minOf(length.toLong(), left).toInt())
        if (count == -1) throw EOFException("Connection closed early")
        left -= count
        return count
    }
}

private class ChunkedInput(private val source: InputStream) : InputStream() {
    private var left = 0L
    private var started = false
    private var done = false

    private fun advance(): Boolean {
        if (done) return false
        if (left > 0) return true
        if (started) source.readLine(16)
        started = true
        val header = source.readLine(256) ?: throw EOFException("Connection closed early")
        left = header.substringBefore(';').trim().toLongOrNull(16)?.takeIf { it >= 0 }
            ?: throw IOException("Bad chunk")
        if (left == 0L) {
            while (!source.readLine(1024).isNullOrEmpty()) {
                // Trailers carry nothing we use.
            }
            done = true
        }
        return !done
    }

    override fun read(): Int {
        if (!advance()) return -1
        val value = source.read()
        if (value == -1) throw EOFException("Connection closed early")
        left--
        return value
    }

    override fun read(target: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (!advance()) return -1
        val count = source.read(target, offset, minOf(length.toLong(), left).toInt())
        if (count == -1) throw EOFException("Connection closed early")
        left -= count
        return count
    }
}

private class ChunkedOutput(private val target: OutputStream) : OutputStream() {
    override fun write(value: Int) = write(byteArrayOf(value.toByte()), 0, 1)

    override fun write(source: ByteArray, offset: Int, length: Int) {
        if (length == 0) return
        target.write("${length.toString(16)}\r\n".toByteArray())
        target.write(source, offset, length)
        target.write("\r\n".toByteArray())
    }

    fun finish() = target.write("0\r\n\r\n".toByteArray())
}
