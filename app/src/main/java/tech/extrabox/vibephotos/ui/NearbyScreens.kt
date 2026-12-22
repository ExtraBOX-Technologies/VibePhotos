package tech.extrabox.vibephotos.ui

import android.Manifest
import android.content.ClipData
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.text.format.DateUtils
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.InsertDriveFile
import androidx.compose.material.icons.automirrored.rounded.Notes
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.NorthEast
import androidx.compose.material.icons.rounded.PriorityHigh
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.SouthWest
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import tech.extrabox.vibephotos.app
import tech.extrabox.vibephotos.data.Source
import tech.extrabox.vibephotos.data.Thumbnail
import tech.extrabox.vibephotos.data.Transfer
import tech.extrabox.vibephotos.data.TrustedDevice
import tech.extrabox.vibephotos.localsend.IncomingOffer
import tech.extrabox.vibephotos.localsend.Peer
import tech.extrabox.vibephotos.localsend.ReceiveState
import tech.extrabox.vibephotos.nearby.Details
import tech.extrabox.vibephotos.nearby.Nearby
import tech.extrabox.vibephotos.nearby.NearbyStatus
import tech.extrabox.vibephotos.nearby.Notices
import tech.extrabox.vibephotos.nearby.Outgoing
import tech.extrabox.vibephotos.nearby.Payload
import tech.extrabox.vibephotos.nearby.RECEIVED_MEDIA
import tech.extrabox.vibephotos.nearby.SendState
import tech.extrabox.vibephotos.nearby.arrivedAt

/** Asks for what LocalSend needs. Returns a function that starts the asking. */
@Composable
private fun rememberNearbyPermission(): () -> Unit {
    val context = LocalContext.current
    val launcher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { results ->
        context.app.nearby.recheck()
        // Once refused for good, Android answers without showing anything.
        if (results[Nearby.LOCAL_NETWORK] == false && !context.app.nearby.hasPermission()) {
            context.startActivity(
                Intent(
                    Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.fromParts("package", context.packageName, null),
                ),
            )
        }
    }
    return {
        launcher.launch(
            buildList {
                if (Build.VERSION.SDK_INT >= Nearby.LOCAL_NETWORK_SDK) add(Nearby.LOCAL_NETWORK)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    add(Manifest.permission.POST_NOTIFICATIONS)
                }
                // Only GrapheneOS lets the user withhold this one. Elsewhere it is always granted.
                add(Manifest.permission.INTERNET)
            }.toTypedArray(),
        )
    }
}

private fun statusText(status: NearbyStatus, name: String): Pair<String, String> = when (status) {
    NearbyStatus.Ready -> "Ready to receive" to "Others see this phone as “$name”."
    NearbyStatus.Starting, NearbyStatus.Off -> "Starting" to "One moment."
    NearbyStatus.NoNetwork -> "Not on a network" to "Join the same Wi-Fi as the other device."
    NearbyStatus.NeedsPermission ->
        "Not allowed yet" to "VibePhotos needs network access to reach devices around you."
    NearbyStatus.Failed -> "Could not start" to "Another app may be in the way. Close it and try again."
}

@Composable
fun NearbyScreen(model: AppViewModel) {
    val context = LocalContext.current
    val nearby = context.app.nearby
    val store = context.app.store
    val status by nearby.status.collectAsStateWithLifecycle()
    val peers by nearby.peers.collectAsStateWithLifecycle()
    val settings by model.settings.collectAsStateWithLifecycle()
    val transfers by store.transfers.collectAsStateWithLifecycle()
    val library by model.library.collectAsStateWithLifecycle()
    val trusted by store.trusted.collectAsStateWithLifecycle()
    val askPermission = rememberNearbyPermission()
    var device by remember { mutableStateOf<Peer?>(null) }
    var text by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) { nearby.browse() }
    val pickFiles = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) {
        if (it.isNotEmpty()) model.toSend = ToSend.Uris(it)
    }

    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .screenInsets()
            .padding(horizontal = 16.dp)
            .padding(top = 14.dp, bottom = 100.dp),
    ) {
        Text("Nearby", style = MaterialTheme.typography.displaySmall)
        Card(Modifier.padding(top = 14.dp)) {
            val (title, detail) = statusText(status, settings.deviceName)
            Row(
                Modifier.padding(start = 10.dp, end = 18.dp, top = 12.dp, bottom = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                ListeningSun(status == NearbyStatus.Ready, Modifier.size(92.dp))
                Column(Modifier.padding(start = 8.dp).weight(1f)) {
                    Text(title, style = MaterialTheme.typography.titleLarge)
                    Text(
                        detail,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (status == NearbyStatus.NeedsPermission) {
                        Button(askPermission, Modifier.padding(top = 8.dp)) { Text("Allow") }
                    }
                }
            }
            val toggle = {
                if (!settings.alwaysReady) askPermission()
                context.app.settings.update { it.copy(alwaysReady = !it.alwaysReady) }
            }
            ListRow(
                "Receive while closed",
                detail = "Shows a quiet notification and uses a little battery.",
                onClick = toggle,
            ) { Switch(settings.alwaysReady, { toggle() }) }
        }

        SectionTitle("Devices")
        if (peers.isEmpty()) {
            Text(
                "Open LocalSend on another phone or computer on this network and it appears here.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                peers.forEach { peer ->
                    Column(
                        Modifier
                            .width(96.dp)
                            .clip(RoundedCornerShape(20.dp))
                            .clickable { device = peer }
                            .padding(vertical = 8.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        DeviceAvatar(peer.deviceType, peer.fingerprint) {
                            if (peer.fingerprint in trusted) Badge(Icons.Rounded.Check)
                        }
                        DeviceName(peer.alias, peer.deviceModel)
                    }
                }
            }
        }

        SectionTitle("Send something")
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            FilledTonalButton({ pickFiles.launch(arrayOf("*/*")) }) {
                Icon(Icons.AutoMirrored.Rounded.InsertDriveFile, null, Modifier.size(18.dp))
                Text("Files", Modifier.padding(start = 8.dp))
            }
            FilledTonalButton({ text = "" }) {
                Icon(Icons.AutoMirrored.Rounded.Notes, null, Modifier.size(18.dp))
                Text("Text", Modifier.padding(start = 8.dp))
            }
        }

        if (transfers.isNotEmpty()) {
            SectionTitle("Recent") { TextButton(store::clearTransfers) { Text("Clear") } }
            Card {
                transfers.take(20).forEach { transfer ->
                    TransferRow(transfer) {
                        val received = library.items.lastOrNull { it.path.trimEnd('/') == RECEIVED_MEDIA }
                        when {
                            transfer.sent -> Unit
                            received != null && transfer.locations.any { "/images/" in it || "/video/" in it } ->
                                model.open(Screen.Album(Source.Folder(received.folderId, received.folder)))
                            else -> context.openFile(transfer.locations.firstOrNull())
                        }
                    }
                }
            }
        }
    }

    device?.let { peer ->
        val isTrusted = peer.fingerprint in trusted
        AlertDialog(
            onDismissRequest = { device = null },
            title = { Text(peer.alias) },
            text = {
                Column {
                    Text(
                        listOfNotNull(
                            peer.deviceModel,
                            peer.address.hostAddress,
                            if (peer.https) null else "Not encrypted",
                        ).joinToString("  ·  "),
                    )
                    if (peer.https) {
                        ListRow("Accept without asking", Modifier.padding(top = 8.dp), onClick = {
                            if (isTrusted) {
                                store.distrust(peer.fingerprint)
                            } else {
                                store.trust(TrustedDevice(peer.fingerprint, peer.alias))
                            }
                        }) { Switch(isTrusted, null) }
                    }
                }
            },
            confirmButton = { TextButton({ device = null }) { Text("Done") } },
        )
    }
    text?.let { value ->
        AlertDialog(
            onDismissRequest = { text = null },
            title = { Text("Send text") },
            text = {
                TextField(
                    value,
                    { text = it },
                    Modifier.fillMaxWidth().heightIn(min = 120.dp, max = 280.dp),
                    placeholder = { Text("A link, a note, a password") },
                )
            },
            confirmButton = {
                TextButton({
                    model.toSend = ToSend.Text(value)
                    text = null
                }, enabled = value.isNotBlank()) { Text("Choose device") }
            },
            dismissButton = { TextButton({ text = null }) { Text("Cancel") } },
        )
    }
}

private fun android.content.Context.openFile(location: String?) {
    val uri = Uri.parse(location ?: return)
    val intent = Intent(Intent.ACTION_VIEW)
        .setDataAndType(uri, contentResolver.getType(uri))
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    try {
        startActivity(Intent.createChooser(intent, null))
    } catch (_: android.content.ActivityNotFoundException) {
        // Nothing on the phone opens it.
    }
}

@Composable
private fun Badge(icon: androidx.compose.ui.graphics.vector.ImageVector, bad: Boolean = false) {
    val color = if (bad) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary
    val content = if (bad) MaterialTheme.colorScheme.onError else MaterialTheme.colorScheme.onPrimary
    Box(Modifier.size(22.dp).background(color, CircleShape), contentAlignment = Alignment.Center) {
        Icon(icon, null, Modifier.size(15.dp), content)
    }
}

@Composable
private fun TransferRow(transfer: Transfer, onClick: () -> Unit) {
    val time = DateUtils.getRelativeTimeSpanString(transfer.time).toString()
    ListRow(
        title = if (transfer.sent) "To ${transfer.device}" else "From ${transfer.device}",
        icon = if (transfer.sent) Icons.Rounded.NorthEast else Icons.Rounded.SouthWest,
        detail = listOfNotNull(
            Notices.files(transfer.fileCount),
            fileSize(transfer.bytes).takeIf { transfer.bytes > 0 },
            "${transfer.failed} missing".takeIf { transfer.failed > 0 },
            time,
        ).joinToString("  ·  "),
        onClick = onClick.takeIf { transfer.locations.isNotEmpty() },
    )
}

/** Says what happens to the details of [files]. [details] is what was found in them, once that is known. */
private fun detailsLabel(files: List<Outgoing>, keep: Boolean, details: Details?): String {
    val kind = when {
        files.all { it.mimeType.startsWith("image/") } -> "photo details"
        files.all { it.mimeType.startsWith("video/") } -> "video details"
        else -> "details"
    }
    val stuck = details?.stuck?.count { it in files } ?: 0
    return when {
        details?.found == false -> "No $kind found"
        !keep && stuck == files.size -> "${kind.replaceFirstChar(Char::uppercase)} can't be removed"
        !keep && stuck > 0 -> "Details can't be removed from $stuck of ${files.size}"
        keep -> "${kind.replaceFirstChar(Char::uppercase)} included"
        else -> "${kind.replaceFirstChar(Char::uppercase)} removed, date kept"
    }
}

/** Works out what the given files are, then shows the send sheet. */
@Composable
fun SendUris(uris: List<Uri>, onClose: () -> Unit) {
    val app = LocalContext.current.app
    val files by produceState<List<Outgoing>?>(null, uris) {
        value = withContext(Dispatchers.IO) { app.nearby.outgoing.describe(uris) }
    }
    val settings by app.settings.settings.collectAsStateWithLifecycle()
    files?.let { SendSheet(Payload.Files(it, settings.keepDetails), onClose = onClose) }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SendSheet(payload: Payload, onClose: () -> Unit) {
    val context = LocalContext.current
    val nearby = context.app.nearby
    val status by nearby.status.collectAsStateWithLifecycle()
    val peers by nearby.peers.collectAsStateWithLifecycle()
    val sends by nearby.sends.collectAsStateWithLifecycle()
    val settings by context.app.settings.settings.collectAsStateWithLifecycle()
    val askPermission = rememberNearbyPermission()
    var pinFor by remember { mutableStateOf<Peer?>(null) }
    var adding by remember { mutableStateOf(false) }
    // Only what this sheet sent may close it, not a transfer still running from before.
    var sentTo by rememberSaveable { mutableStateOf(emptySet<String>()) }
    fun send(peer: Peer, what: Payload, pin: String? = null) {
        sentTo = sentTo + peer.fingerprint
        nearby.send(peer, what, pin)
    }
    LaunchedEffect(Unit) {
        nearby.clearFinishedSends()
        nearby.browse()
    }
    val sharing = rememberSharing()
    // The user's answers about files whose details cannot be removed.
    var leftOut by remember { mutableStateOf(emptySet<Uri>()) }
    var asTheyAre by remember { mutableStateOf(emptySet<Uri>()) }
    var question by remember { mutableStateOf<Pair<List<Outgoing>, (Payload) -> Unit>?>(null) }
    val what = when (payload) {
        is Payload.Files ->
            Payload.Files(payload.files.filter { it.uri !in leftOut }, settings.keepDetails, asTheyAre)
        is Payload.Text -> payload
    }
    val details by produceState<Details?>(null, payload) {
        if (payload is Payload.Files) value = withContext(Dispatchers.IO) { nearby.outgoing.examine(payload.files) }
    }
    val scope = rememberCoroutineScope()
    fun settled(then: (Payload) -> Unit) {
        if (what !is Payload.Files || what.keepDetails) return then(what)
        scope.launch {
            val stuck = snapshotFlow { details }.filterNotNull().first().stuck
                .filter { it in what.files && it.uri !in what.asTheyAre }
            if (stuck.isEmpty()) then(what) else question = stuck to then
        }
    }

    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val close = {
        nearby.clearFinishedSends()
        onClose()
    }
    val finished = sends.arrivedAt(sentTo) && question == null && !adding
    LaunchedEffect(finished) {
        if (finished) {
            // Long enough to see that it arrived, or to tap another device.
            delay(1200)
            sheet.hide()
            close()
        }
    }
    ModalBottomSheet(onDismissRequest = close, sheetState = sheet) {
        Column(Modifier.padding(horizontal = 20.dp).padding(bottom = 22.dp).animateContentSize()) {
            PayloadSummary(what)
            if (what is Payload.Files && what.files.any { it.isMedia }) {
                val keep = settings.keepDetails
                FilterChip(
                    selected = !keep,
                    onClick = { context.app.settings.update { it.copy(keepDetails = !keep) } },
                    label = { Text(detailsLabel(what.files.filter { it.isMedia }, keep, details)) },
                    leadingIcon = {
                        Icon(
                            if (keep || details?.stuck?.any { it in what.files } == true) Icons.Rounded.Info else Icons.Rounded.Shield,
                            null,
                            Modifier.size(18.dp),
                        )
                    },
                )
            }

            if (status == NearbyStatus.Ready && (peers.isNotEmpty() || sends.isNotEmpty())) {
                // A device keeps its place while something is on its way to it.
                val shown = (peers + sends.values.map { it.peer }).distinctBy { it.fingerprint }
                LazyRow(
                    Modifier.padding(top = 14.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    items(shown, key = { it.fingerprint }) { peer ->
                        SendTarget(peer, sends[peer.fingerprint]?.state) { state ->
                            when {
                                state == null || state is SendState.Failed -> settled { send(peer, it) }
                                state is SendState.NeedsPin -> pinFor = peer
                                state.isActive -> nearby.cancelSend(peer.fingerprint)
                            }
                        }
                    }
                }
                sends.values.map { it.state }.filterIsInstance<SendState.Failed>().forEach {
                    Text(
                        it.message,
                        Modifier.padding(top = 10.dp),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            } else {
                val (title, detail) = when (status) {
                    NearbyStatus.Ready -> "Looking for devices" to
                        "Open LocalSend on the other device. It has to be on the same network."
                    else -> statusText(status, settings.deviceName)
                }
                Row(
                    Modifier.padding(vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    ListeningSun(status == NearbyStatus.Ready, Modifier.size(84.dp))
                    Column {
                        Text(title, style = MaterialTheme.typography.titleMedium)
                        Text(
                            detail,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        if (status == NearbyStatus.NeedsPermission) {
                            Button(askPermission, Modifier.padding(top = 8.dp)) { Text("Allow") }
                        }
                    }
                }
            }

            FlowRow(
                Modifier.padding(top = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (what is Payload.Files && what.files.isNotEmpty()) {
                    FilledTonalButton({ sharing.files(what.files) }) {
                        Icon(Icons.Rounded.Share, null, Modifier.size(18.dp))
                        Text("Other apps", Modifier.padding(start = 8.dp))
                    }
                }
                if (status == NearbyStatus.Ready) {
                    OutlinedButton({ adding = true }) { Text("Enter address") }
                }
            }
        }
    }

    question?.let { (stuck, then) ->
        StuckDialog((what as Payload.Files).files, stuck, onDismiss = { question = null }) { chosen, exceptions ->
            question = null
            leftOut = leftOut + (what.files - chosen.toSet()).map { it.uri }
            asTheyAre = asTheyAre + exceptions
            then(what.copy(files = chosen, asTheyAre = asTheyAre))
        }
    }
    pinFor?.let { peer ->
        PinDialog(peer.alias, onDismiss = { pinFor = null }) { pin ->
            pinFor = null
            send(peer, what, pin)
        }
    }
    LaunchedEffect(sends) {
        // Ask for the PIN as soon as it turns out to be needed.
        sends.values.find { it.state == SendState.NeedsPin(wrong = false) }?.let { pinFor = it.peer }
    }
    if (adding) AddressDialog { adding = false }
}

private fun String.isMedia() = startsWith("image/") || startsWith("video/")

@Composable
private fun PayloadSummary(payload: Payload) {
    when (payload) {
        is Payload.Text -> {
            Text("Send text", style = MaterialTheme.typography.titleLarge)
            Text(
                payload.text,
                Modifier.padding(vertical = 8.dp),
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        is Payload.Files -> {
            val size = payload.files.sumOf { it.size.coerceAtLeast(0) }
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val kind = when {
                    payload.files.all { it.mimeType.startsWith("image/") } -> "photo"
                    payload.files.all { it.mimeType.startsWith("video/") } -> "video"
                    else -> "file"
                }
                Text(
                    "Send ${counted(payload.files.size, kind)}",
                    style = MaterialTheme.typography.titleLarge,
                )
                Text(fileSize(size), color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            LazyRow(
                Modifier.padding(vertical = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                items(payload.files.take(30)) { file ->
                    Box(
                        Modifier
                            .size(72.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .background(MaterialTheme.colorScheme.surfaceContainerHighest),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (file.mimeType.isMedia()) {
                            AsyncImage(
                                Thumbnail(file.uri, 0),
                                file.name,
                                Modifier.fillMaxSize(),
                                contentScale = ContentScale.Crop,
                            )
                        } else {
                            Text(
                                file.name,
                                Modifier.padding(6.dp),
                                style = MaterialTheme.typography.labelSmall,
                                maxLines = 3,
                                overflow = TextOverflow.Ellipsis,
                                textAlign = TextAlign.Center,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SendTarget(peer: Peer, state: SendState?, onClick: (SendState?) -> Unit) {
    val detail = when (state) {
        null -> peer.deviceModel ?: if (peer.https) null else "Not encrypted"
        SendState.Preparing -> "Preparing"
        SendState.Waiting -> "Waiting"
        is SendState.Sending -> "${(state.fraction * 100).toInt()}%"
        is SendState.NeedsPin -> if (state.wrong) "Wrong PIN" else "Needs PIN"
        is SendState.Done -> if (state.skipped > 0) "Took ${state.sent}" else "Sent"
        is SendState.Failed -> "Try again"
    }
    Column(
        Modifier
            .width(92.dp)
            .clip(RoundedCornerShape(20.dp))
            .clickable(
                enabled = state !is SendState.Done,
                onClickLabel = if (state?.isActive == true) "Cancel" else "Send to ${peer.alias}",
            ) { onClick(state) }
            .padding(vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        DeviceAvatar(
            peer.deviceType,
            peer.fingerprint,
            progress = when (state) {
                SendState.Preparing, SendState.Waiting -> -1f
                is SendState.Sending -> state.fraction
                else -> null
            },
        ) {
            if (state is SendState.Done) Badge(Icons.Rounded.Check)
            if (state is SendState.Failed) Badge(Icons.Rounded.PriorityHigh, bad = true)
        }
        DeviceName(peer.alias, detail)
    }
}

@Composable
private fun PinDialog(name: String, onDismiss: () -> Unit, onPin: (String) -> Unit) {
    var pin by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("PIN for $name") },
        text = {
            TextField(
                pin,
                { pin = it.take(32) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
            )
        },
        confirmButton = { TextButton({ onPin(pin) }, enabled = pin.isNotEmpty()) { Text("Send") } },
        dismissButton = { TextButton(onDismiss) { Text("Cancel") } },
    )
}

@Composable
private fun AddressDialog(onClose: () -> Unit) {
    val nearby = LocalContext.current.app.nearby
    val scope = rememberCoroutineScope()
    var address by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("Enter address") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("LocalSend shows a device's address on its receive screen.")
                TextField(
                    address,
                    {
                        address = it
                        failed = false
                    },
                    singleLine = true,
                    isError = failed,
                    placeholder = { Text("192.168.1.20") },
                    supportingText = if (failed) {
                        { Text("No LocalSend device answered there.") }
                    } else {
                        null
                    },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                )
            }
        },
        confirmButton = {
            TextButton({
                busy = true
                scope.launch {
                    val found = nearby.connect(address)
                    busy = false
                    if (found == null) failed = true else onClose()
                }
            }, enabled = !busy && address.isNotBlank()) { Text(if (busy) "Looking" else "Find") }
        },
        dismissButton = { TextButton(onClose) { Text("Cancel") } },
    )
}

/** Shows up over any screen when something is coming in. */
@Composable
fun IncomingSheet(onShowReceived: (Source) -> Unit) {
    val state by LocalContext.current.app.nearby.receiving.collectAsStateWithLifecycle()
    val offer = state.offer ?: return
    // Each transfer gets its own sheet. A shared one, once swiped away, would hide the next transfer too.
    key(offer.sessionId) { IncomingSheet(state, offer, onShowReceived) }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun IncomingSheet(state: ReceiveState, offer: IncomingOffer, onShowReceived: (Source) -> Unit) {
    val context = LocalContext.current
    val nearby = context.app.nearby
    val dismiss = { nearby.dismissReceived(offer) }
    // Swiping away a question or a transfer by accident would lose it.
    val sheet = rememberModalBottomSheetState(
        skipPartiallyExpanded = true,
        confirmValueChange = { value ->
            value != SheetValue.Hidden ||
                nearby.receiving.value is ReceiveState.Finished || nearby.receiving.value is ReceiveState.Message
        },
    )
    ModalBottomSheet(onDismissRequest = dismiss, sheetState = sheet) {
        Column(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 22.dp)
                .padding(bottom = 24.dp)
                .animateContentSize(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            when (val now = state) {
                ReceiveState.Idle -> Unit
                is ReceiveState.Asking -> Asking(now.offer)
                is ReceiveState.Receiving -> {
                    Sender(now.offer)
                    Text("Receiving from ${now.offer.sender.alias}", style = MaterialTheme.typography.titleLarge)
                    val fraction = if (now.bytesTotal == 0L) 1f else (now.bytesDone.toDouble() / now.bytesTotal).toFloat()
                    LinearProgressIndicator({ fraction }, Modifier.fillMaxWidth())
                    Text(
                        "${now.filesDone} of ${counted(now.fileCount, "file")}  ·  " +
                            "${fileSize(now.bytesDone)} of ${fileSize(now.bytesTotal)}",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    OutlinedButton(nearby::cancelReceiving) { Text("Stop") }
                }
                is ReceiveState.Finished -> {
                    val library by context.app.library.library.collectAsStateWithLifecycle()
                    val media = now.saved.any { it.mimeType.isMedia() }
                    Sender(now.offer)
                    Text(
                        when {
                            now.saved.isEmpty() -> "Nothing arrived"
                            now.failed > 0 -> "Received ${now.saved.size} of ${now.saved.size + now.failed}"
                            else -> "Received ${counted(now.saved.size, "file")}"
                        },
                        style = MaterialTheme.typography.titleLarge,
                    )
                    Text(
                        when {
                            now.cancelled -> "The transfer was stopped."
                            now.saved.isEmpty() -> "The connection was lost. Ask ${now.offer.sender.alias} to send again."
                            now.failed > 0 -> "Some files did not make it. Ask ${now.offer.sender.alias} to send them again."
                            media && now.saved.all { it.mimeType.isMedia() } ->
                                "Saved in the Received album."
                            media -> "Photos and videos are in the Received album. Other files are in Download."
                            else -> "Saved in Download, in the Received folder."
                        },
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        TextButton(dismiss) { Text("Done") }
                        if (now.saved.isNotEmpty()) {
                            Button({
                                dismiss()
                                val folder = library.items.lastOrNull { it.path.trimEnd('/') == RECEIVED_MEDIA }
                                if (media && folder != null) {
                                    onShowReceived(Source.Folder(folder.folderId, folder.folder))
                                } else {
                                    context.openFile(now.saved.first().location)
                                }
                            }) { Text("Show") }
                        }
                    }
                }
                is ReceiveState.Message -> {
                    val clipboard = LocalClipboard.current
                    val scope = rememberCoroutineScope()
                    Sender(now.offer)
                    Text("Message from ${now.offer.sender.alias}", style = MaterialTheme.typography.titleLarge)
                    Card(color = MaterialTheme.colorScheme.surfaceContainerHighest) {
                        SelectionContainer {
                            Text(
                                now.text,
                                Modifier
                                    .heightIn(max = 260.dp)
                                    .verticalScroll(rememberScrollState())
                                    .padding(16.dp),
                            )
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        TextButton(dismiss) { Text("Done") }
                        Button({
                            scope.launch {
                                clipboard.setClipEntry(ClipEntry(ClipData.newPlainText("Message", now.text)))
                                dismiss()
                            }
                        }) { Text("Copy") }
                    }
                }
            }
        }
    }
}

@Composable
private fun Sender(offer: IncomingOffer) {
    DeviceAvatar(offer.sender.deviceType, offer.provenFingerprint ?: offer.sender.fingerprint, size = 72.dp)
}

@Composable
private fun Asking(offer: IncomingOffer) {
    val nearby = LocalContext.current.app.nearby
    var chosen by remember(offer) { mutableStateOf(offer.files.map { it.id }.toSet()) }
    var always by remember(offer) { mutableStateOf(false) }
    var choosing by remember(offer) { mutableStateOf(false) }
    Sender(offer)
    Text(
        "${offer.sender.alias} wants to send you ${Notices.describe(offer)}",
        style = MaterialTheme.typography.titleLarge,
        textAlign = TextAlign.Center,
    )
    Text(
        listOfNotNull(fileSize(offer.totalBytes), offer.sender.deviceModel).joinToString("  ·  "),
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    if (choosing) {
        LazyColumn(Modifier.heightIn(max = 280.dp)) {
            items(offer.files, key = { it.id }) { file ->
                val toggle = { chosen = if (file.id in chosen) chosen - file.id else chosen + file.id }
                ListRow(file.fileName, detail = fileSize(file.size), onClick = toggle) {
                    Checkbox(file.id in chosen, { toggle() })
                }
            }
        }
    } else if (offer.files.size > 1) {
        TextButton({ choosing = true }) { Text("Choose which") }
    }
    if (offer.provenFingerprint != null) {
        ListRow("Always accept from this device", onClick = { always = !always }) {
            Switch(always, { always = it })
        }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        OutlinedButton({ nearby.decline(offer.sessionId) }, Modifier.weight(1f)) { Text("Decline") }
        Button(
            { nearby.accept(offer, chosen, always) },
            Modifier.weight(1f),
            enabled = chosen.isNotEmpty(),
        ) { Text(if (chosen.size == offer.files.size) "Accept" else "Accept ${chosen.size}") }
    }
}

@Composable
fun SettingsScreen(model: AppViewModel) {
    val context = LocalContext.current
    val app = context.app
    val settings by model.settings.collectAsStateWithLifecycle()
    val trusted by app.store.trusted.collectAsStateWithLifecycle()
    var naming by remember { mutableStateOf(false) }
    var pinning by remember { mutableStateOf(false) }
    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .screenInsets()
            .padding(horizontal = 16.dp)
            .padding(bottom = 24.dp),
    ) {
        Row(Modifier.padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(model::back) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back") }
            Text("Settings", style = MaterialTheme.typography.titleLarge)
        }
        SectionTitle("Library")
        Card {
            val flip = { app.settings.update { it.copy(newestFirst = !it.newestFirst) } }
            ListRow(
                "Newest at the top",
                detail = "Off, the library opens at the bottom with the newest photos.",
                onClick = flip,
            ) { Switch(settings.newestFirst, { flip() }) }
            AskToDeleteSetting()
            val replace = { app.settings.update { it.copy(replaceTurned = !it.replaceTurned, askTurned = false) } }
            ListRow(
                "Replace the original when rotating",
                detail = "Off, a rotated copy is made and the original stays as it is.",
                onClick = replace,
            ) { Switch(settings.replaceTurned, { replace() }) }
        }
        SectionTitle("Nearby")
        Card {
            ListRow("Name of this phone", detail = settings.deviceName, onClick = { naming = true })
            ListRow(
                "PIN",
                detail = if (settings.pin.isEmpty()) "Off. Anyone nearby can ask to send." else "Senders have to enter it",
                onClick = { pinning = true },
            )
            val details = { app.settings.update { it.copy(keepDetails = !it.keepDetails) } }
            ListRow(
                "Include photo and video details when sending",
                detail = "Such as where they were taken and with which camera. The date always goes along, " +
                    "so they stay in order.",
                onClick = details,
            ) { Switch(settings.keepDetails, { details() }) }
        }
        if (trusted.isNotEmpty()) {
            SectionTitle("Accepted without asking")
            Card {
                trusted.values.forEach { device ->
                    ListRow(device.alias) {
                        TextButton({ app.store.distrust(device.fingerprint) }) { Text("Remove") }
                    }
                }
            }
        }
        Text(
            "VibePhotos ${tech.extrabox.vibephotos.BuildConfig.VERSION_NAME}. Works with LocalSend, " +
                "an independent open-source project.",
            Modifier.padding(top = 24.dp),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    if (naming) {
        NameDialog("Name of this phone", settings.deviceName, "Save", { naming = false }) { name ->
            app.settings.update { it.copy(deviceName = name) }
            naming = false
        }
    }
    if (pinning) {
        val hint = "Leave empty to turn it off"
        EntryDialog("PIN", settings.pin, "Save", { pinning = false }, digits = true, hintWhenEmpty = hint) { pin ->
            app.settings.update { it.copy(pin = pin) }
            pinning = false
        }
    }
}
