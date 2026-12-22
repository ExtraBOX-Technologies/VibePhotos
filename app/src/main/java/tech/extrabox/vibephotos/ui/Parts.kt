package tech.extrabox.vibephotos.ui

import android.text.format.Formatter
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Computer
import androidx.compose.material.icons.rounded.Dns
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.PhoneAndroid
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect

@Composable
fun fileSize(bytes: Long): String = Formatter.formatShortFileSize(LocalContext.current, bytes)

fun duration(milliseconds: Long): String {
    val seconds = milliseconds / 1000
    val hours = seconds / 3600
    return if (hours > 0) {
        "%d:%02d:%02d".format(hours, seconds / 60 % 60, seconds % 60)
    } else {
        "%d:%02d".format(seconds / 60, seconds % 60)
    }
}

fun counted(count: Int, one: String, many: String = one + "s") =
    if (count == 1) "1 $one" else "%,d $many".format(count)

/** An icon with its name under it, for the bars that act on photos. */
@Composable
fun LabeledAction(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    tint: Color = MaterialTheme.colorScheme.onSurface,
) {
    val color = if (enabled) tint else tint.copy(alpha = 0.35f)
    Column(
        modifier
            .clip(RoundedCornerShape(16.dp))
            .clickable(enabled = enabled, onClickLabel = label, onClick = onClick)
            .padding(horizontal = 6.dp, vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        Icon(icon, contentDescription = null, tint = color)
        Text(label, style = MaterialTheme.typography.labelSmall, color = color, maxLines = 1)
    }
}

/** A row in a list of settings or shortcuts. */
@Composable
fun ListRow(
    title: String,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    detail: String? = null,
    onClick: (() -> Unit)? = null,
    trailing: @Composable () -> Unit = {},
) {
    Row(
        modifier
            .fillMaxWidth()
            .then(if (onClick == null) Modifier else Modifier.clickable(onClick = onClick))
            .padding(horizontal = 18.dp, vertical = 14.dp),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) Icon(icon, null, tint = MaterialTheme.colorScheme.primary)
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            if (detail != null) {
                Text(
                    detail,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        trailing()
    }
}

@Composable
fun Card(
    modifier: Modifier = Modifier,
    color: Color = MaterialTheme.colorScheme.surfaceContainer,
    content: @Composable () -> Unit,
) {
    Surface(modifier.fillMaxWidth(), RoundedCornerShape(24.dp), color, content = { Column { content() } })
}

@Composable
fun SectionTitle(text: String, modifier: Modifier = Modifier, action: @Composable () -> Unit = {}) {
    Row(
        modifier.fillMaxWidth().padding(top = 22.dp, bottom = 10.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(text, style = MaterialTheme.typography.titleLarge)
        action()
    }
}

@Composable
fun EmptyState(
    icon: ImageVector,
    title: String,
    text: String,
    modifier: Modifier = Modifier,
    action: @Composable () -> Unit = {},
) {
    Column(
        modifier.fillMaxSize().padding(PaddingValues(horizontal = 40.dp)),
        verticalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            Modifier.size(84.dp).background(MaterialTheme.colorScheme.surfaceContainer, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Icon(icon, null, Modifier.size(38.dp), MaterialTheme.colorScheme.primary)
        }
        Text(title, style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center)
        Text(
            text,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        action()
    }
}

fun deviceIcon(type: String?): ImageVector = when (type) {
    "mobile" -> Icons.Rounded.PhoneAndroid
    "web" -> Icons.Rounded.Language
    "headless" -> Icons.Rounded.Terminal
    "server" -> Icons.Rounded.Dns
    else -> Icons.Rounded.Computer
}

/** Each device keeps one colour, taken from its certificate, so it is easy to find again. */
fun deviceColor(fingerprint: String): Color {
    val hue = (fingerprint.take(4).toIntOrNull(16) ?: fingerprint.hashCode()).mod(360)
    return Color.hsl(hue.toFloat(), 0.42f, 0.56f)
}

@Composable
fun DeviceAvatar(
    type: String?,
    fingerprint: String,
    modifier: Modifier = Modifier,
    size: Dp = 60.dp,
    /** Progress from 0 to 1, a negative number while there is no telling, or null for none. */
    progress: Float? = null,
    badge: @Composable () -> Unit = {},
) {
    Box(modifier.size(size + 10.dp), contentAlignment = Alignment.Center) {
        Box(
            Modifier.size(size).background(deviceColor(fingerprint), CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Icon(deviceIcon(type), null, Modifier.size(size * 0.46f), Color.White)
        }
        when {
            progress == null -> Unit
            progress < 0 -> CircularProgressIndicator(Modifier.fillMaxSize(), strokeWidth = 3.dp)
            else -> CircularProgressIndicator({ progress }, Modifier.fillMaxSize(), strokeWidth = 3.dp)
        }
        Box(Modifier.align(Alignment.BottomEnd)) { badge() }
    }
}

@Composable
fun DeviceName(name: String, detail: String?, modifier: Modifier = Modifier) {
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        Text(
            name,
            style = MaterialTheme.typography.labelLarge,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (detail != null) {
            Text(
                detail,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/** The sun from the icon, sending out rings while the phone is listening. */
@Composable
fun ListeningSun(active: Boolean, modifier: Modifier = Modifier) {
    val color = MaterialTheme.colorScheme.primary
    val phase = if (active) {
        rememberInfiniteTransition(label = "listening").animateFloat(
            initialValue = 0f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(tween(2600, easing = LinearEasing), RepeatMode.Restart),
            label = "ring",
        )
    } else {
        null
    }
    Canvas(modifier) {
        val core = size.minDimension * 0.17f
        val reach = size.minDimension / 2 - core
        // Read here, not in composition, so only the drawing repeats.
        phase?.value?.let { now ->
            for (ring in 0..1) {
                val step = (now + ring / 2f) % 1f
                drawCircle(
                    color.copy(alpha = (1 - step) * 0.55f),
                    radius = core + reach * step,
                    style = Stroke(width = size.minDimension * 0.028f),
                )
            }
        }
        drawCircle(if (active) color else color.copy(alpha = 0.35f), core)
    }
}

/** Something that may have changed in another app, such as Android's settings. Looked up again on the way back. */
@Composable
fun <T> rememberOnResume(look: () -> T): T {
    var value by remember { mutableStateOf(look()) }
    LifecycleResumeEffect(Unit) {
        value = look()
        onPauseOrDispose { }
    }
    return value
}
