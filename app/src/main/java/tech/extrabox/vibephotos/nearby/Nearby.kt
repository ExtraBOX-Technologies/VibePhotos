package tech.extrabox.vibephotos.nearby

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.Uri
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiManager
import android.os.Build
import android.os.PowerManager
import java.io.File
import java.io.IOException
import java.net.InetAddress
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import tech.extrabox.vibephotos.data.SettingsStore
import tech.extrabox.vibephotos.data.Store
import tech.extrabox.vibephotos.data.Transfer
import tech.extrabox.vibephotos.data.TrustedDevice
import tech.extrabox.vibephotos.localsend.DEFAULT_PORT
import tech.extrabox.vibephotos.localsend.DeviceInfo
import tech.extrabox.vibephotos.localsend.Discovery
import tech.extrabox.vibephotos.localsend.FileOffer
import tech.extrabox.vibephotos.localsend.FileSink
import tech.extrabox.vibephotos.localsend.Identity
import tech.extrabox.vibephotos.localsend.IncomingOffer
import tech.extrabox.vibephotos.localsend.OutgoingFile
import tech.extrabox.vibephotos.localsend.Peer
import tech.extrabox.vibephotos.localsend.ReceiveHost
import tech.extrabox.vibephotos.localsend.ReceiveServer
import tech.extrabox.vibephotos.localsend.ReceiveState
import tech.extrabox.vibephotos.localsend.SendException
import tech.extrabox.vibephotos.localsend.SendFailure
import tech.extrabox.vibephotos.localsend.SendProgress
import tech.extrabox.vibephotos.localsend.Sender
import tech.extrabox.vibephotos.localsend.lanInterfaces
import tech.extrabox.vibephotos.localsend.toPeer

enum class NearbyStatus { Off, Starting, Ready, NeedsPermission, NoNetwork, Failed }

sealed interface SendState {
    data object Preparing : SendState

    data object Waiting : SendState

    data class Sending(val fraction: Float, val filesDone: Int, val fileCount: Int) : SendState

    data class NeedsPin(val wrong: Boolean) : SendState

    data class Done(val sent: Int, val skipped: Int) : SendState

    data class Failed(val message: String) : SendState

    val isActive: Boolean get() = this is Preparing || this is Waiting || this is Sending
}

data class Sending(val peer: Peer, val what: Payload, val state: SendState)

/** Whether every one of these [devices] took everything it was sent. */
fun Map<String, Sending>.arrivedAt(devices: Set<String>): Boolean = devices.isNotEmpty() &&
    filterKeys { it in devices }.values.let { sends ->
        sends.isNotEmpty() && sends.all { it.state is SendState.Done && it.state.skipped == 0 }
    }

sealed interface Payload {
    data class Files(
        val files: List<Outgoing>,
        val keepDetails: Boolean,
        /** These may go with their details either way, as those cannot be removed. */
        val asTheyAre: Set<Uri> = emptySet(),
    ) : Payload

    data class Text(val text: String) : Payload
}

/** LocalSend for the whole app. Runs while something [hold]s it: a screen, or the service. */
@OptIn(ExperimentalCoroutinesApi::class)
class Nearby(
    private val context: Context,
    private val scope: CoroutineScope,
    private val store: Store,
    private val settings: SettingsStore,
) {
    private class Engine(
        val server: ReceiveServer,
        val discovery: Discovery,
        val sender: Sender,
    )

    private val received = ReceivedFiles(context)
    val outgoing = OutgoingFiles(context)
    private var identity: Identity? = null

    private val engine = MutableStateFlow<Engine?>(null)
    private val holders = MutableStateFlow<Set<String>>(emptySet())
    private val rechecks = MutableStateFlow(0)

    private val mutableStatus = MutableStateFlow(NearbyStatus.Off)
    val status: StateFlow<NearbyStatus> = mutableStatus.asStateFlow()

    val receiving: StateFlow<ReceiveState> = engine
        .flatMapLatest { it?.server?.state ?: flowOf(ReceiveState.Idle) }
        .stateIn(scope, SharingStarted.Eagerly, ReceiveState.Idle)

    val peers: StateFlow<List<Peer>> = engine
        .flatMapLatest { it?.discovery?.peers ?: flowOf(emptyMap()) }
        .map { peers -> peers.values.sortedBy { it.alias.lowercase() } }
        .stateIn(scope, SharingStarted.Eagerly, emptyList())

    private val mutableSends = MutableStateFlow<Map<String, Sending>>(emptyMap())

    /** Transfers from this phone, by the fingerprint of the device they go to. */
    val sends: StateFlow<Map<String, Sending>> = mutableSends.asStateFlow()
    private val sendJobs = HashMap<String, Job>()

    /** Whether a transfer is under way that should survive the app being closed. */
    val busy: StateFlow<Boolean> = combine(receiving, sends) { incoming, outgoing ->
        incoming is ReceiveState.Receiving || outgoing.values.any { it.state.isActive }
    }.stateIn(scope, SharingStarted.Eagerly, false)

    private val wifi = context.getSystemService(WifiManager::class.java)
    private val multicast = wifi.createMulticastLock("vibephotos").apply { setReferenceCounted(false) }

    init {
        scope.launch(Dispatchers.IO) {
            outgoing.clearCache()
            combine(holders, rechecks) { holders, _ -> holders.isNotEmpty() }.collect(::reconcile)
        }
        scope.launch {
            receiving.collect { state ->
                if (state is ReceiveState.Finished) recordReceived(state)
            }
        }
        scope.launch { busy.collect { if (it) hold(TRANSFER) else release(TRANSFER) } }
        watchNetwork()
        watchScreen()
    }

    fun hold(tag: String) = holders.update { it + tag }

    fun release(tag: String) = holders.update { it - tag }

    /** Looks again after a permission or setting changed. */
    fun recheck() = rechecks.update { it + 1 }

    fun hasPermission(): Boolean {
        val internet = context.checkSelfPermission(Manifest.permission.INTERNET)
        if (internet != PackageManager.PERMISSION_GRANTED) return false
        return Build.VERSION.SDK_INT < LOCAL_NETWORK_SDK ||
            context.checkSelfPermission(LOCAL_NETWORK) == PackageManager.PERMISSION_GRANTED
    }

    private fun reconcile(wanted: Boolean) {
        val running = engine.value
        if (!wanted || !hasPermission()) {
            if (running != null) {
                engine.value = null
                running.discovery.stop()
                running.server.close()
                multicast.release()
            }
            mutableStatus.value = if (wanted) NearbyStatus.NeedsPermission else NearbyStatus.Off
            return
        }
        if (running == null) {
            mutableStatus.value = NearbyStatus.Starting
            try {
                multicast.acquire()
                engine.value = start()
            } catch (_: IOException) {
                multicast.release()
                mutableStatus.value = NearbyStatus.Failed
                return
            } catch (_: SecurityException) {
                // GrapheneOS lets the user take the network permission away at any time.
                multicast.release()
                mutableStatus.value = NearbyStatus.NeedsPermission
                return
            }
        }
        mutableStatus.value =
            if (lanInterfaces().isEmpty()) NearbyStatus.NoNetwork else NearbyStatus.Ready
    }

    private fun start(): Engine {
        val identity = identity ?: Identity
            .loadOrCreate(File(context.noBackupFilesDir, "localsend.p12"))
            .also { identity = it }
        var port = DEFAULT_PORT
        fun self() = DeviceInfo(
            alias = settings.settings.value.deviceName,
            deviceModel = Build.MODEL,
            deviceType = "mobile",
            fingerprint = identity.fingerprint,
            port = port,
        )
        val sender = Sender(identity, ::self)
        val discovery = Discovery(scope, ::self, sender)
        val host = object : ReceiveHost {
            override val info get() = self()
            override val pin get() = settings.settings.value.pin.ifEmpty { null }

            override fun acceptsWithoutAsking(provenFingerprint: String) =
                provenFingerprint in store.trusted.value

            override fun open(offer: IncomingOffer, file: FileOffer): FileSink = received.open(file)

            override fun onPeerRegistered(info: DeviceInfo, address: InetAddress) =
                discovery.add(info.toPeer(address, info.fingerprint))

            override fun onReceiverCancelled(address: InetAddress, sessionId: String) =
                sender.receiverCancelled(address, sessionId)
        }
        val server = ReceiveServer(identity, DEFAULT_PORT, host)
        port = server.port
        discovery.start()
        return Engine(server, discovery, sender)
    }

    /** Looks for devices until cancelled. */
    suspend fun browse() {
        engine.collectLatestNotNull { it.discovery.browse() }
    }

    private suspend fun MutableStateFlow<Engine?>.collectLatestNotNull(block: suspend (Engine) -> Unit) {
        flatMapLatest { engine ->
            kotlinx.coroutines.flow.flow<Unit> { if (engine != null) block(engine) }
        }.collect { }
    }

    /** Adds a device by its address, for networks where it cannot be found by itself. */
    suspend fun connect(address: String): Peer? = withContext(Dispatchers.IO) {
        val running = engine.value ?: return@withContext null
        val host = address.trim().substringBefore(':')
        val port = address.trim().substringAfter(':', "").toIntOrNull() ?: DEFAULT_PORT
        if (!host.matches(IPV4)) return@withContext null
        try {
            running.sender.probe(InetAddress.getByName(host), port).also(running.discovery::add)
        } catch (_: IOException) {
            null
        }
    }

    // region Receiving

    fun accept(offer: IncomingOffer, fileIds: Set<String>, alwaysFromNowOn: Boolean = false) {
        val fingerprint = offer.provenFingerprint
        if (alwaysFromNowOn && fingerprint != null) {
            store.trust(TrustedDevice(fingerprint, offer.sender.alias))
        }
        engine.value?.server?.accept(offer.sessionId, fileIds)
    }

    fun decline(sessionId: String) {
        engine.value?.server?.decline(sessionId)
    }

    fun acceptAll(sessionId: String) {
        val offer = (receiving.value as? ReceiveState.Asking)?.offer ?: return
        if (offer.sessionId == sessionId) accept(offer, offer.files.mapTo(HashSet()) { it.id })
    }

    fun cancelReceiving() {
        val running = engine.value ?: return
        val offer = (receiving.value as? ReceiveState.Receiving)?.offer
        running.server.cancel()
        if (offer != null) scope.launch { running.sender.cancelIncoming(offer) }
    }

    fun dismissReceived(offer: IncomingOffer) {
        engine.value?.server?.dismiss(offer.sessionId)
    }

    private fun recordReceived(state: ReceiveState.Finished) {
        val received = state.saved.size
        if (received == 0 && !state.cancelled && state.failed == 0) return
        val names = state.saved.map { it.name }.toSet()
        store.record(
            Transfer(
                id = 0,
                sent = false,
                device = state.offer.sender.alias,
                fileCount = received,
                failed = state.failed,
                bytes = state.offer.files.filter { it.fileName in names }.sumOf { it.size },
                time = System.currentTimeMillis(),
                locations = state.saved.map { it.location },
            ),
        )
    }

    // endregion
    // region Sending

    fun send(peer: Peer, payload: Payload, pin: String? = null) {
        val key = peer.fingerprint
        if (mutableSends.value[key]?.state?.isActive == true) return
        val running = engine.value ?: return
        fun show(state: SendState) =
            mutableSends.update { it + (key to Sending(peer, payload, state)) }
        show(SendState.Preparing)
        sendJobs[key] = scope.launch {
            try {
                val files = withContext(Dispatchers.IO) { payload.toFiles() }
                val result = running.sender.send(peer, files, pin) { progress ->
                    show(
                        when (progress) {
                            SendProgress.Waiting -> SendState.Waiting
                            is SendProgress.Sending -> SendState.Sending(
                                fraction = if (progress.bytesTotal == 0L) {
                                    1f
                                } else {
                                    (progress.bytesDone.toDouble() / progress.bytesTotal).toFloat()
                                },
                                filesDone = progress.filesDone,
                                fileCount = progress.fileCount,
                            )
                        },
                    )
                }
                // A message is answered with "nothing to transfer", which is success.
                val sent = if (payload is Payload.Text) 1 else result.sent
                show(SendState.Done(sent, if (payload is Payload.Text) 0 else result.skipped))
                store.record(
                    Transfer(
                        id = 0,
                        sent = true,
                        device = peer.alias,
                        fileCount = sent,
                        failed = 0,
                        bytes = files.sumOf { it.size },
                        time = System.currentTimeMillis(),
                        locations = emptyList(),
                    ),
                )
            } catch (e: CancellationException) {
                mutableSends.update { it - key }
                throw e
            } catch (e: SendException) {
                show(
                    when (e.reason) {
                        SendFailure.PinRequired -> SendState.NeedsPin(wrong = false)
                        SendFailure.PinWrong -> SendState.NeedsPin(wrong = true)
                        else -> SendState.Failed(explain(e.reason, peer))
                    },
                )
            } catch (e: DetailsNotRemovable) {
                show(SendState.Failed("${e.message}. Nothing was sent."))
            } catch (_: IOException) {
                show(SendState.Failed("A file could not be read. Nothing was sent."))
            } catch (_: SecurityException) {
                show(SendState.Failed("VibePhotos no longer has access to these files."))
            } finally {
                if (mutableSends.value.none { it.key != key && it.value.state.isActive }) {
                    outgoing.clearCache()
                }
            }
        }
    }

    private fun Payload.toFiles(): List<OutgoingFile> = when (this) {
        is Payload.Files -> outgoing.prepare(files, keepDetails, asTheyAre)
        is Payload.Text -> {
            val bytes = text.toByteArray()
            listOf(
                OutgoingFile("text", "message.txt", "text/plain", bytes.size.toLong(), preview = text) {
                    bytes.inputStream()
                },
            )
        }
    }

    private fun explain(reason: SendFailure, peer: Peer): String = when (reason) {
        SendFailure.Declined -> "${peer.alias} declined."
        SendFailure.Busy -> "${peer.alias} is busy with another transfer. Try again in a moment."
        SendFailure.TooManyAttempts -> "Too many wrong PINs. Wait a few minutes and try again."
        SendFailure.Unreachable -> "${peer.alias} did not answer. Check that it is on the same network."
        SendFailure.WrongDevice ->
            "A different device answered in place of ${peer.alias}. Nothing was sent."
        else -> "The connection to ${peer.alias} was lost before everything was sent."
    }

    fun cancelSend(fingerprint: String) {
        sendJobs[fingerprint]?.cancel()
    }

    /** Forgets finished transfers, once the user has moved on. */
    fun clearFinishedSends() {
        mutableSends.update { sends -> sends.filterValues { it.state.isActive } }
    }

    // endregion

    private fun watchNetwork() {
        val request = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .addTransportType(NetworkCapabilities.TRANSPORT_ETHERNET)
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .build()
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) = changed()

            override fun onLost(network: Network) = changed()

            private fun changed() {
                engine.value?.discovery?.rejoin()
                recheck()
            }
        }
        context.getSystemService(ConnectivityManager::class.java)
            .registerNetworkCallback(request, callback)
    }

    /**
     * Hearing announcements keeps the Wi-Fi radio busier, so it stops while the screen is off.
     * Devices that already know this phone can still reach it.
     */
    private fun watchScreen() {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                if (engine.value == null) return
                if (context.getSystemService(PowerManager::class.java).isInteractive || busy.value) {
                    multicast.acquire()
                } else {
                    multicast.release()
                }
            }
        }
        val screen = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_SCREEN_OFF)
        }
        context.registerReceiver(receiver, screen)
    }

    companion object {
        const val LOCAL_NETWORK_SDK = 37
        const val LOCAL_NETWORK = "android.permission.ACCESS_LOCAL_NETWORK"
        private const val TRANSFER = "transfer"
        private val IPV4 = Regex("""\d{1,3}(\.\d{1,3}){3}""")
    }
}
