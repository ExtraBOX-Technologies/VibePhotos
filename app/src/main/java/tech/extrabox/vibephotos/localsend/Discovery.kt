package tech.extrabox.vibephotos.localsend

import java.io.IOException
import java.net.DatagramPacket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.MulticastSocket
import java.net.NetworkInterface
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.serialization.SerializationException

/**
 * Finds LocalSend devices nearby. Announcing over multicast is the quick way; asking every address
 * on the network one by one is the fallback for routers that drop multicast.
 */
class Discovery(
    private val scope: CoroutineScope,
    private val self: () -> DeviceInfo,
    private val sender: Sender,
) {
    private val mutablePeers = MutableStateFlow<Map<String, Peer>>(emptyMap())
    val peers: StateFlow<Map<String, Peer>> = mutablePeers.asStateFlow()

    @Volatile
    private var socket: MulticastSocket? = null
    private var listener: Job? = null

    fun start() {
        if (listener?.isActive == true) return
        listener = scope.launch(Dispatchers.IO) { listen() }
    }

    fun stop() {
        listener?.cancel()
        listener = null
        socket?.close()
        socket = null
        mutablePeers.value = emptyMap()
    }

    /** Joins again after the phone changed networks. */
    fun rejoin() {
        mutablePeers.value = emptyMap()
        socket?.close()
    }

    fun add(peer: Peer) {
        if (peer.fingerprint.isEmpty() || peer.fingerprint.equals(self().fingerprint, true)) return
        mutablePeers.update { it + (peer.fingerprint to peer) }
    }

    /** Keeps the list fresh for as long as the caller is looking at it. */
    suspend fun browse() = coroutineScope {
        launch(Dispatchers.IO) {
            delay(SCAN_AFTER_MS)
            while (isActive) {
                if (mutablePeers.value.isEmpty()) scan()
                delay(SCAN_EVERY_MS)
            }
        }
        while (isActive) {
            announce()
            delay(ANNOUNCE_EVERY_MS)
            val oldest = System.currentTimeMillis() - FORGET_AFTER_MS
            mutablePeers.update { peers -> peers.filterValues { it.lastSeen >= oldest } }
        }
    }

    suspend fun announce() = withContext(Dispatchers.IO) {
        broadcast(self().copy(announce = true))
    }

    private suspend fun listen() {
        while (currentCoroutineContext().isActive) {
            try {
                val joined = MulticastSocket(null).apply {
                    reuseAddress = true
                    bind(InetSocketAddress(DEFAULT_PORT))
                    val group = InetSocketAddress(InetAddress.getByName(MULTICAST_GROUP), DEFAULT_PORT)
                    lanInterfaces().forEach { (network, _) -> runCatching { joinGroup(group, network) } }
                }
                socket = joined
                broadcast(self().copy(announce = true))
                val packet = DatagramPacket(ByteArray(MAX_PACKET), MAX_PACKET)
                while (!joined.isClosed) {
                    packet.length = MAX_PACKET
                    joined.receive(packet)
                    heard(String(packet.data, 0, packet.length, Charsets.UTF_8), packet.address)
                }
            } catch (_: IOException) {
                socket?.close()
                // The network changed or went away. Try again shortly.
            }
            delay(RETRY_MS)
        }
    }

    private fun heard(text: String, from: InetAddress) {
        if (!from.isLocal()) return
        val info = try {
            wire.decodeFromString(DeviceInfo.serializer(), text)
        } catch (_: SerializationException) {
            return
        } catch (_: IllegalArgumentException) {
            return
        }
        if (info.fingerprint.isEmpty() || info.fingerprint.equals(self().fingerprint, true)) return
        val peer = info.toPeer(from, provenFingerprint = null)
        add(peer)
        if (info.announce != true) return
        scope.launch(Dispatchers.IO) {
            try {
                val fingerprint = peer.fingerprint.takeIf { peer.https }
                sender.probe(peer.address, peer.port, peer.https, fingerprint)
            } catch (_: IOException) {
                broadcast(self().copy(announce = false))
            }
        }
    }

    private fun broadcast(info: DeviceInfo) {
        val data = wire.encodeToString(DeviceInfo.serializer(), info).toByteArray()
        val group = InetAddress.getByName(MULTICAST_GROUP)
        for ((network, address) in lanInterfaces()) {
            try {
                MulticastSocket(InetSocketAddress(address, 0)).use {
                    it.networkInterface = network
                    it.send(DatagramPacket(data, data.size, group, DEFAULT_PORT))
                }
            } catch (_: IOException) {
                // This network does not carry multicast. The scan covers it.
            }
        }
    }

    /** Asks every neighbour on each /24 we are on. */
    suspend fun scan() = coroutineScope {
        val slots = Semaphore(SCAN_PARALLEL)
        lanInterfaces().map { it.second }.distinct().take(MAX_SCANNED_NETWORKS).flatMap { own ->
            val prefix = own.address
            (1..254).filter { it != prefix[3].toInt() and 0xFF }.map { last ->
                async(Dispatchers.IO) {
                    slots.withPermit {
                        val address = InetAddress.getByAddress(
                            byteArrayOf(prefix[0], prefix[1], prefix[2], last.toByte()),
                        )
                        try {
                            add(sender.probe(address, DEFAULT_PORT, connectTimeoutMs = SCAN_TIMEOUT_MS))
                        } catch (_: IOException) {
                            // Nobody there.
                        }
                    }
                }
            }
        }.awaitAll()
        Unit
    }

    private companion object {
        const val MAX_PACKET = 8 * 1024
        const val ANNOUNCE_EVERY_MS = 4_000L
        const val FORGET_AFTER_MS = 20_000L
        const val SCAN_AFTER_MS = 2_500L
        const val SCAN_EVERY_MS = 12_000L
        const val SCAN_PARALLEL = 48
        const val SCAN_TIMEOUT_MS = 500
        const val MAX_SCANNED_NETWORKS = 2
        const val RETRY_MS = 1_500L
    }
}

/**
 * Carriers hand phones addresses that look private, but everyone else on that network is a stranger.
 * These are the names Android gives mobile data, its IPv4 translation, and tunnels.
 */
internal fun NetworkInterface.isMobileData(): Boolean = NOT_LAN.containsMatchIn(name)

private val NOT_LAN = Regex("^(v4-)?(rmnet|ccmni|pdp|ppp|tun|wg|clat|dummy|seth|umts|wwan)")

/** The IPv4 networks this device is directly on. */
fun lanInterfaces(): List<Pair<NetworkInterface, Inet4Address>> {
    return try {
        NetworkInterface.getNetworkInterfaces().toList()
            .filter { it.isUp && !it.isLoopback && !it.isPointToPoint && !it.isMobileData() }
            .flatMap { network ->
                network.inetAddresses.toList()
                    .filterIsInstance<Inet4Address>()
                    .filter { it.isLocal() }
                    .map { network to it }
            }
    } catch (_: IOException) {
        emptyList()
    }
}
