package tech.extrabox.vibephotos.edit

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import androidx.core.graphics.ColorUtils
import androidx.core.graphics.withSave
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.sin

/**
 * Draws marks in the picture's own pixels. The screen and the saved file both use this, so what is
 * seen while editing is what comes out.
 */
class MarkPainter {
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    // No soft edge, which would let a trace of what is underneath through.
    private val cover = Paint().apply { color = Color.BLACK }
    private val path = Path()

    fun draw(canvas: Canvas, mark: Mark) {
        path.rewind()
        when (mark) {
            is Mark.Line -> {
                trace(mark.spots)
                pen(mark.color, mark.width)
                if (mark.seeThrough) line.alpha = HIGHLIGHT_ALPHA
                canvas.drawPath(path, line)
            }
            is Mark.Arrow -> {
                val length = hypot(mark.to.x - mark.from.x, mark.to.y - mark.from.y)
                val angle = atan2(mark.to.y - mark.from.y, mark.to.x - mark.from.x)
                val head = min(mark.width * 4.5f, length * 0.6f)
                path.moveTo(mark.from.x, mark.from.y)
                path.lineTo(mark.to.x, mark.to.y)
                for (side in listOf(-HEAD_ANGLE, HEAD_ANGLE)) {
                    path.moveTo(mark.to.x, mark.to.y)
                    path.lineTo(mark.to.x - head * cos(angle + side), mark.to.y - head * sin(angle + side))
                }
                pen(mark.color, mark.width)
                canvas.drawPath(path, line)
            }
            is Mark.Frame -> {
                pen(mark.color, mark.width)
                val area = mark.area
                canvas.drawRoundRect(area.left, area.top, area.right, area.bottom, mark.width, mark.width, line)
            }
            is Mark.Cover -> canvas.drawRect(whole(mark.area), cover)
            is Mark.Label -> canvas.withSave {
                rotate(-90f * mark.turns, mark.middle.x, mark.middle.y)
                val layout = layout(mark)
                translate(mark.middle.x - layout.width / 2f, mark.middle.y - layout.height / 2f)
                // An edge in the opposite shade keeps text readable on any picture.
                layout.paint.run {
                    style = Paint.Style.STROKE
                    strokeWidth = mark.size / 6
                    strokeJoin = Paint.Join.ROUND
                    color = if (ColorUtils.calculateLuminance(mark.color) > 0.4) Color.BLACK else Color.WHITE
                }
                layout.draw(this)
                layout.paint.run {
                    style = Paint.Style.FILL
                    color = mark.color
                }
                layout.draw(this)
            }
        }
    }

    /** Whether [spot] is on the writing of [label], with [slack] around it for a fingertip. */
    fun touches(label: Mark.Label, spot: Spot, slack: Float): Boolean {
        val layout = layout(label)
        val sideways = label.turns % 2 == 1
        val across = (if (sideways) layout.height else layout.width) / 2f + slack
        val down = (if (sideways) layout.width else layout.height) / 2f + slack
        return spot.x in label.middle.x - across..label.middle.x + across &&
            spot.y in label.middle.y - down..label.middle.y + down
    }

    private fun layout(label: Mark.Label): StaticLayout {
        val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = label.size
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        }
        val wanted = ceil(Layout.getDesiredWidth(label.text, paint)).coerceAtMost(label.room).coerceAtLeast(1f)
        return StaticLayout.Builder.obtain(label.text, 0, label.text.length, paint, wanted.toInt() + 1)
            .setAlignment(Layout.Alignment.ALIGN_CENTER)
            .build()
    }

    private fun pen(color: Int, width: Float) {
        line.color = color
        line.strokeWidth = width
    }

    private fun trace(spots: List<Spot>) {
        val first = spots.firstOrNull() ?: return
        path.moveTo(first.x, first.y)
        // A tap leaves a dot.
        if (spots.size == 1) path.lineTo(first.x + 0.1f, first.y)
        for (i in 1 until spots.size) {
            val a = spots[i - 1]
            val b = spots[i]
            path.quadTo(a.x, a.y, (a.x + b.x) / 2, (a.y + b.y) / 2)
        }
        if (spots.size > 1) path.lineTo(spots.last().x, spots.last().y)
    }

    private companion object {
        const val HIGHLIGHT_ALPHA = 105
        const val HEAD_ANGLE = (PI / 6).toFloat()
    }
}

/** The pixels [area] touches, including those only partly inside. */
fun whole(area: Area) = Rect(
    floor(area.left).toInt(),
    floor(area.top).toInt(),
    ceil(area.right).toInt(),
    ceil(area.bottom).toInt(),
)

/** Places [seen], turned, in the middle of a space of [width] by [height], as large as fits. */
fun placement(
    seen: Area,
    turns: Int,
    width: Float,
    height: Float,
    zoom: Float = 1f,
    panX: Float = 0f,
    panY: Float = 0f,
) = Matrix().apply {
    postTranslate(-seen.middle.x, -seen.middle.y)
    postRotate(90f * turns)
    val scale = fit(seen, turns, width, height) * zoom
    postScale(scale, scale)
    postTranslate(width / 2 + panX, height / 2 + panY)
}

fun fit(seen: Area, turns: Int, width: Float, height: Float): Float {
    val across = if (turns % 2 == 0) seen.width else seen.height
    val down = if (turns % 2 == 0) seen.height else seen.width
    return min(width / across, height / down)
}

fun Canvas.drawPicture(bitmap: Bitmap, picture: Area, paint: Paint) =
    drawBitmap(bitmap, null, RectF(picture.left, picture.top, picture.right, picture.bottom), paint)
