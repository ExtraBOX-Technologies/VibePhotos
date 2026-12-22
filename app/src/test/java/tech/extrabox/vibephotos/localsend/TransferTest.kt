package tech.extrabox.vibephotos.localsend

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.net.InetAddress
import java.util.concurrent.ConcurrentHashMap
import kotlin.random.Random
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class TransferTest {
    private val receiverIdentity = Identity.create()
    private val senderIdentity = Identity.create()
    private val host = FakeHost(receiverIdentity)
    private val server = ReceiveServer(receiverIdentity, 0, host)
    private val sender = Sender(senderIdentity) {
        DeviceInfo(alias = "Sender", fingerprint = senderIdentity.fingerprint)
    }
    private val loopback = InetAddress.getByName("127.0.0.1")
    private val peer = Peer(
        receiverIdentity.fingerprint, "Receiver", loopback, server.port, true, null, null, 0,
    )

    @After
    fun close() = server.close()

    private class FakeHost(identity: Identity) : ReceiveHost {
        override val info = DeviceInfo(alias = "Receiver", fingerprint = identity.fingerprint)
        override var pin: String? = null
        val trusted = mutableSetOf<String>()
        val saved = ConcurrentHashMap<String, ByteArray>()
        val aborted = ConcurrentHashMap.newKeySet<String>()
        val registered = ConcurrentHashMap.newKeySet<String>()
        var full = false

        override fun acceptsWithoutAsking(provenFingerprint: String) = provenFingerprint in trusted

        override fun open(offer: IncomingOffer, file: FileOffer): FileSink {
            if (full) throw IOException("No space left")
            return object : FileSink {
                override val output = ByteArrayOutputStream()

                override fun commit(): SavedFile {
                    saved[file.fileName] = output.toByteArray()
                    return SavedFile(file.fileName, file.fileType, "memory")
                }

                override fun abort() {
                    aborted += file.fileName
                }
            }
        }

        override fun onPeerRegistered(info: DeviceInfo, address: InetAddress) {
            registered += info.fingerprint
        }

        override fun onReceiverCancelled(address: InetAddress, sessionId: String) = Unit
    }

    private fun file(name: String, bytes: ByteArray, size: Long = bytes.size.toLong()) =
        OutgoingFile(name, name, "image/jpeg", size) { ByteArrayInputStream(bytes) }

    private suspend fun asked(): IncomingOffer =
        (server.state.first { it is ReceiveState.Asking } as ReceiveState.Asking).offer

    private fun dismiss() = server.dismiss(checkNotNull(server.state.value.offer).sessionId)

    private fun failure(block: suspend () -> Unit): SendFailure = runBlocking {
        try {
            withTimeout(15_000) { block() }
            fail("Expected the transfer to fail")
            error("unreachable")
        } catch (e: SendException) {
            e.reason
        }
    }

    @Test
    fun filesArriveIntactAfterAccepting() = runBlocking {
        val files = (1..12).associate { "photo$it.jpg" to Random.nextBytes(it * 90_001) }
        val result = async { sender.send(peer, files.map { file(it.key, it.value) }) }
        val offer = asked()
        assertEquals("Sender", offer.sender.alias)
        assertEquals(senderIdentity.fingerprint, offer.provenFingerprint)
        server.accept(offer.sessionId, offer.files.map { it.id }.toSet())
        assertEquals(SendResult(12, 0), result.await())
        files.forEach { (name, bytes) -> assertArrayEquals(bytes, host.saved[name]) }
        val finished = server.state.first { it is ReceiveState.Finished } as ReceiveState.Finished
        assertEquals(12, finished.saved.size)
        assertEquals(0, finished.failed)
    }

    @Test
    fun dismissingAnEarlierTransferLeavesALaterOneAlone() = runBlocking {
        suspend fun receive(name: String): String {
            val result = async { sender.send(peer, listOf(file(name, ByteArray(10)))) }
            val offer = asked()
            server.accept(offer.sessionId, setOf(name))
            result.await()
            return offer.sessionId
        }
        val first = receive("a.jpg")
        val second = receive("b.jpg")
        server.dismiss(first)
        assertEquals(second, server.state.value.offer?.sessionId)
        server.dismiss(second)
        assertEquals(ReceiveState.Idle, server.state.value)
    }

    @Test
    fun onlyTheChosenFilesAreTransferred() = runBlocking {
        val result = async {
            sender.send(peer, listOf(file("a.jpg", ByteArray(10)), file("b.jpg", ByteArray(10))))
        }
        server.accept(asked().sessionId, setOf("b.jpg"))
        assertEquals(SendResult(1, 1), result.await())
        assertEquals(setOf("b.jpg"), host.saved.keys)
    }

    @Test
    fun decliningTransfersNothing() {
        val reason = failure {
            kotlinx.coroutines.coroutineScope {
                launch(Dispatchers.IO) { server.decline(asked().sessionId) }
                sender.send(peer, listOf(file("a.jpg", ByteArray(10))))
            }
        }
        assertEquals(SendFailure.Declined, reason)
        assertTrue(host.saved.isEmpty())
        assertEquals(ReceiveState.Idle, server.state.value)
    }

    @Test
    fun trustedDevicesSkipTheQuestionAndOthersDoNot() = runBlocking {
        host.trusted += senderIdentity.fingerprint
        assertEquals(1, sender.send(peer, listOf(file("a.jpg", ByteArray(10)))).sent)
        dismiss()

        val stranger = Identity.create()
        // Claims the trusted fingerprint, but can only prove its own.
        val liar = Sender(stranger) { DeviceInfo(fingerprint = senderIdentity.fingerprint) }
        val reason = failure { liar.send(peer, listOf(file("evil.jpg", ByteArray(10)))) }
        assertEquals(SendFailure.Declined, reason)
        assertFalse(host.saved.containsKey("evil.jpg"))
    }

    @Test
    fun aDifferentDeviceAtTheSameAddressGetsNothing() {
        val expected = peer.copy(fingerprint = Identity.create().fingerprint)
        val reason = failure { sender.send(expected, listOf(file("a.jpg", ByteArray(10)))) }
        assertEquals(SendFailure.WrongDevice, reason)
        assertEquals(ReceiveState.Idle, server.state.value)
    }

    @Test
    fun pinIsAskedForCheckedAndLockedAfterThreeMistakes() {
        host.pin = "4821"
        host.trusted += senderIdentity.fingerprint
        val files = listOf(file("a.jpg", ByteArray(10)))
        assertEquals(SendFailure.PinRequired, failure { sender.send(peer, files) })
        assertEquals(1, runBlocking { sender.send(peer, files, pin = "4821") }.sent)
        dismiss()
        repeat(3) { assertEquals(SendFailure.PinWrong, failure { sender.send(peer, files, pin = "1") }) }
        assertEquals(SendFailure.TooManyAttempts, failure { sender.send(peer, files, pin = "4821") })
    }

    @Test
    fun aSecondSenderIsToldToWait() = runBlocking {
        val first = async { sender.send(peer, listOf(file("a.jpg", ByteArray(10)))) }
        val offer = asked()
        val second = failure { sender.send(peer, listOf(file("b.jpg", ByteArray(10)))) }
        assertEquals(SendFailure.Busy, second)
        server.accept(offer.sessionId, setOf("a.jpg"))
        assertEquals(1, first.await().sent)
    }

    @Test
    fun aFileLargerThanAnnouncedIsRefused() {
        host.trusted += senderIdentity.fingerprint
        val stream = file("a.jpg", ByteArray(100), size = 100)
        // Same id in the offer with a smaller size than what is then uploaded.
        val body = PrepareUploadRequest(
            DeviceInfo(fingerprint = senderIdentity.fingerprint),
            mapOf("a.jpg" to FileOffer("a.jpg", "a.jpg", 50)),
        )
        val https = java.net.URI("https://127.0.0.1:${server.port}$API/prepare-upload").toURL()
        val answer = post(https, wire.encodeToString(PrepareUploadRequest.serializer(), body).toByteArray())
        assertEquals(200, answer.first)
        val ticket = wire.decodeFromString(PrepareUploadResponse.serializer(), answer.second)
        val upload = "sessionId=${ticket.sessionId}&fileId=a.jpg&token=${ticket.files["a.jpg"]}"
        val url = java.net.URI("https://127.0.0.1:${server.port}$API/upload?$upload").toURL()
        assertEquals(400, post(url, stream.open().readBytes()).first)
        assertTrue("a.jpg" in host.aborted)
        assertTrue(host.saved.isEmpty())
    }

    private fun post(url: java.net.URL, body: ByteArray): Pair<Int, String> {
        val connection = url.openConnection() as javax.net.ssl.HttpsURLConnection
        connection.sslSocketFactory = senderIdentity.sslContext(null).socketFactory
        connection.setHostnameVerifier { _, _ -> true }
        connection.requestMethod = "POST"
        connection.doOutput = true
        connection.outputStream.use { it.write(body) }
        val status = connection.responseCode
        val stream = if (status < 400) connection.inputStream else connection.errorStream
        return status to (stream?.use { it.readBytes().decodeToString() } ?: "")
    }

    @Test
    fun stoppingTheSenderLeavesNoHalfFileAndFreesTheReceiver() = runBlocking {
        host.trusted += senderIdentity.fingerprint
        val endless = object : java.io.InputStream() {
            override fun read() = 1

            override fun read(target: ByteArray, offset: Int, length: Int): Int {
                Thread.sleep(5)
                return length
            }
        }
        val job = launch(Dispatchers.IO) {
            sender.send(peer, listOf(OutgoingFile("big", "big.mp4", "video/mp4", 1L shl 40) { endless }))
        }
        withTimeout(10_000) {
            server.state.first { it is ReceiveState.Receiving && it.bytesDone > 0 }
            job.cancelAndJoin()
            val end = server.state.first { it is ReceiveState.Finished } as ReceiveState.Finished
            assertTrue(end.cancelled || end.failed == 1)
            while ("big.mp4" !in host.aborted) delay(20)
        }
        dismiss()
        assertEquals(1, sender.send(peer, listOf(file("next.jpg", ByteArray(10)))).sent)
    }

    @Test
    fun aFullPhoneIsReportedNotIgnored() {
        host.trusted += senderIdentity.fingerprint
        host.full = true
        val reason = failure { sender.send(peer, listOf(file("a.jpg", ByteArray(10)))) }
        assertEquals(SendFailure.Interrupted, reason)
        assertEquals(1, (server.state.value as ReceiveState.Finished).failed)
    }

    @Test
    fun probingIdentifiesADeviceByItsCertificate() = runBlocking {
        val found = sender.probe(loopback, server.port)
        assertEquals("Receiver", found.alias)
        assertEquals(receiverIdentity.fingerprint, found.fingerprint)
        assertEquals(setOf(senderIdentity.fingerprint), host.registered)
    }

    @Test
    fun identitySurvivesARestart() {
        val file = File.createTempFile("identity", ".p12").apply { delete() }
        try {
            val first = Identity.loadOrCreate(file)
            assertEquals(first.fingerprint, Identity.loadOrCreate(file).fingerprint)
            assertEquals(3, first.certificate.version)
        } finally {
            file.delete()
        }
    }

    @Test
    fun namesFromOutsideCannotEscapeTheFolder() {
        assertEquals("passwd", safeFileName("../../etc/passwd"))
        assertEquals("evil.jpg", safeFileName("C:\\temp\\evil.jpg"))
        assertEquals("hidden", safeFileName(".hidden"))
        assertEquals("file", safeFileName("../"))
        assertTrue(safeFileName("a".repeat(400) + ".jpeg").let { it.length <= 120 && it.endsWith(".jpeg") })
    }

    @Test
    fun onlyLocalAddressesCount() {
        fun local(address: String) = InetAddress.getByName(address).isLocal()
        listOf("192.168.1.4", "10.0.2.2", "172.16.9.9", "100.101.1.1", "fe80::1", "fd00::1")
            .forEach { assertTrue(it, local(it)) }
        listOf("8.8.8.8", "100.128.0.1", "172.32.0.1", "2606:4700::1111")
            .forEach { assertFalse(it, local(it)) }
    }
}
