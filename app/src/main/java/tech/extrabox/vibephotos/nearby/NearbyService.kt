package tech.extrabox.vibephotos.nearby

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import android.text.format.Formatter
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import tech.extrabox.vibephotos.App
import tech.extrabox.vibephotos.MainActivity
import tech.extrabox.vibephotos.R
import tech.extrabox.vibephotos.app
import tech.extrabox.vibephotos.localsend.IncomingOffer
import tech.extrabox.vibephotos.localsend.ReceiveState

/** Keeps LocalSend reachable while the app is closed, and transfers alive if it is closed mid-way. */
class NearbyService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        val nearby = app.nearby
        show(app.notices.ongoing(ReceiveState.Idle, emptyList()))
        nearby.hold(TAG)
        scope.launch {
            combine(nearby.receiving, nearby.sends) { receiving, sends ->
                app.notices.ongoing(receiving, sends.values.filter { it.state.isActive })
            }.collect(::show)
        }
        scope.launch {
            combine(app.settings.settings, nearby.busy) { settings, busy -> settings.alwaysReady || busy }
                .distinctUntilChanged()
                .collectLatest { needed -> if (!needed) stopSelf() }
        }
    }

    @SuppressLint("InlinedApi")
    private fun show(notification: Notification) {
        ServiceCompat.startForeground(
            this,
            Notices.ONGOING_ID,
            notification,
            ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE,
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_STICKY

    override fun onDestroy() {
        scope.cancel()
        app.nearby.release(TAG)
        super.onDestroy()
    }

    companion object {
        private const val TAG = "service"

        /** Starts the service whenever it is needed. It stops by itself. */
        fun keepInStep(app: App, scope: CoroutineScope): Job = scope.launch {
            combine(app.settings.settings, app.nearby.busy) { settings, busy ->
                settings.alwaysReady || busy
            }.distinctUntilChanged().collect { needed -> if (needed) start(app) }
        }

        fun start(context: Context) {
            try {
                ContextCompat.startForegroundService(
                    context,
                    Intent(context, NearbyService::class.java),
                )
            } catch (_: IllegalStateException) {
                // Not allowed from the background just now. Opening the app starts it again.
            }
        }
    }
}

/** The notifications around transfers. */
class Notices(private val context: Context) {
    private val manager = context.getSystemService(NotificationManager::class.java)

    init {
        manager.createNotificationChannels(
            listOf(
                NotificationChannel(OFFERS, "Incoming files", NotificationManager.IMPORTANCE_HIGH)
                    .apply { description = "Someone nearby wants to send you something" },
                NotificationChannel(RESULTS, "Finished transfers", NotificationManager.IMPORTANCE_LOW),
                NotificationChannel(ONGOING, "Receiving in the background", NotificationManager.IMPORTANCE_MIN)
                    .apply { setShowBadge(false) },
            ),
        )
    }

    private fun builder(channel: String) = NotificationCompat.Builder(context, channel)
        .setSmallIcon(R.drawable.ic_nearby)
        .setColor(context.getColor(R.color.ic_launcher_background))
        .setContentIntent(openApp())

    private fun openApp(): PendingIntent = PendingIntent.getActivity(
        context,
        0,
        Intent(context, MainActivity::class.java).setAction(MainActivity.ACTION_NEARBY),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    fun ongoing(receiving: ReceiveState, sends: List<Sending>): Notification {
        val builder = builder(ONGOING).setOngoing(true).setOnlyAlertOnce(true).setSilent(true)
        val send = sends.firstOrNull()
        when {
            receiving is ReceiveState.Receiving -> {
                builder.setContentTitle("Receiving from ${receiving.offer.sender.alias}")
                    .setContentText("${receiving.filesDone} of ${receiving.fileCount} files")
                    .setProgress(PROGRESS, percent(receiving.bytesDone, receiving.bytesTotal), false)
            }
            send != null -> {
                val state = send.state as? SendState.Sending
                builder.setContentTitle("Sending to ${send.peer.alias}")
                    .setContentText(
                        if (state == null) {
                            "Waiting for an answer"
                        } else {
                            "${state.filesDone} of ${state.fileCount} files"
                        },
                    )
                    .setProgress(PROGRESS, ((state?.fraction ?: 0f) * PROGRESS).toInt(), state == null)
            }
            else -> builder.setContentTitle("Ready to receive")
                .setContentText("Devices nearby can send you files with LocalSend")
        }
        return builder.build()
    }

    private fun percent(done: Long, total: Long): Int =
        if (total == 0L) PROGRESS else (done.toDouble() / total * PROGRESS).toInt()

    fun offer(offer: IncomingOffer) {
        val count = offer.files.size
        val size = Formatter.formatShortFileSize(context, offer.totalBytes)
        manager.notify(
            OFFER_ID,
            builder(OFFERS)
                .setContentTitle("${describe(offer).replaceFirstChar(Char::uppercase)} from ${offer.sender.alias}")
                .setContentText(if (count == 1) "${offer.files[0].fileName}, $size" else size)
                .setCategory(NotificationCompat.CATEGORY_CALL)
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
                .setAutoCancel(true)
                .setDeleteIntent(OfferReceiver.intent(context, offer.sessionId, accept = false))
                .addAction(0, "Decline", OfferReceiver.intent(context, offer.sessionId, accept = false))
                .addAction(0, "Accept", OfferReceiver.intent(context, offer.sessionId, accept = true))
                .build(),
        )
    }

    fun withdrawOffer() = manager.cancel(OFFER_ID)

    fun message(sender: String, text: String) {
        manager.notify(
            RESULT_ID,
            builder(OFFERS)
                .setContentTitle("Message from $sender")
                .setContentText(text)
                .setStyle(NotificationCompat.BigTextStyle().bigText(text))
                .setAutoCancel(true)
                .build(),
        )
    }

    fun finished(state: ReceiveState.Finished) {
        val saved = state.saved.size
        val title = when {
            saved == 0 -> "Nothing arrived from ${state.offer.sender.alias}"
            else -> "Received ${files(saved)} from ${state.offer.sender.alias}"
        }
        manager.notify(
            RESULT_ID,
            builder(RESULTS)
                .setContentTitle(title)
                .setContentText(if (state.failed > 0) "${files(state.failed)} did not arrive" else null)
                .setAutoCancel(true)
                .build(),
        )
    }

    companion object {
        const val ONGOING_ID = 1
        private const val OFFER_ID = 2
        private const val RESULT_ID = 3
        private const val OFFERS = "offers"
        private const val RESULTS = "results"
        private const val ONGOING = "ongoing"
        private const val PROGRESS = 1000

        fun files(count: Int) = if (count == 1) "1 file" else "$count files"

        /** "3 photos", "a video", or "5 files" when they are mixed. */
        fun describe(offer: IncomingOffer): String {
            val count = offer.files.size
            return when {
                offer.files.all { it.fileType.startsWith("image/") } ->
                    if (count == 1) "a photo" else "$count photos"
                offer.files.all { it.fileType.startsWith("video/") } ->
                    if (count == 1) "a video" else "$count videos"
                else -> if (count == 1) "a file" else "$count files"
            }
        }
    }
}

/** Accept and Decline on the notification. */
class OfferReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val sessionId = intent.getStringExtra(SESSION) ?: return
        val nearby = context.app.nearby
        if (intent.getBooleanExtra(ACCEPT, false)) nearby.acceptAll(sessionId) else nearby.decline(sessionId)
        context.app.notices.withdrawOffer()
    }

    companion object {
        private const val SESSION = "session"
        private const val ACCEPT = "accept"

        fun intent(context: Context, sessionId: String, accept: Boolean): PendingIntent {
            return PendingIntent.getBroadcast(
                context,
                if (accept) 1 else 0,
                Intent(context, OfferReceiver::class.java)
                    .putExtra(SESSION, sessionId)
                    .putExtra(ACCEPT, accept),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
        }
    }
}

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val expected = intent.action == Intent.ACTION_BOOT_COMPLETED ||
            intent.action == Intent.ACTION_MY_PACKAGE_REPLACED
        if (expected && context.app.settings.settings.value.alwaysReady) NearbyService.start(context)
    }
}

/** Turns receiving in the background on and off from quick settings. */
class ReceiveTile : TileService() {
    private var watcher: Job? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    override fun onStartListening() {
        watcher = scope.launch {
            app.settings.settings.map { it.alwaysReady }.distinctUntilChanged().collect { on ->
                qsTile?.run {
                    state = if (on) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
                    updateTile()
                }
            }
        }
    }

    override fun onStopListening() {
        watcher?.cancel()
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    override fun onClick() {
        app.settings.update { it.copy(alwaysReady = !it.alwaysReady) }
    }
}
