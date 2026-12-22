package tech.extrabox.vibephotos.edit

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * What the user did to a picture. Everything is measured in pixels of the original, upright and
 * uncropped, so marks stay where they were drawn when the picture is cropped or turned later.
 */
data class Edits(
    /** Quarter turns clockwise. */
    val turns: Int = 0,
    /** The part to keep, or null for all of it. */
    val crop: Area? = null,
    val marks: List<Mark> = emptyList(),
) {
    val onlyTurned get() = turns != 0 && crop == null && marks.isEmpty()

    fun turned() = copy(turns = (turns + 1) % 4)

    fun plus(mark: Mark) = copy(marks = marks + mark)
}

data class Spot(val x: Float, val y: Float)

data class Area(val left: Float, val top: Float, val right: Float, val bottom: Float) {
    val width get() = right - left
    val height get() = bottom - top
    val middle get() = Spot((left + right) / 2, (top + bottom) / 2)

    operator fun contains(spot: Spot) = spot.x in left..right && spot.y in top..bottom

    companion object {
        fun between(a: Spot, b: Spot) = Area(min(a.x, b.x), min(a.y, b.y), max(a.x, b.x), max(a.y, b.y))
    }
}

sealed interface Mark {
    data class Line(val spots: List<Spot>, val color: Int, val width: Float, val seeThrough: Boolean) : Mark

    data class Arrow(val from: Spot, val to: Spot, val color: Int, val width: Float) : Mark

    data class Frame(val area: Area, val color: Int, val width: Float) : Mark

    /** A solid block. Blurred text can sometimes be worked out again; this cannot. */
    data class Cover(val area: Area) : Mark

    data class Label(
        val text: String,
        val middle: Spot,
        val color: Int,
        val size: Float,
        /** Lines break at this width. */
        val room: Float,
        /** How the picture was turned when this was written, so it reads upright. */
        val turns: Int,
    ) : Mark
}

/** The sides of the crop that a finger has hold of. None of them means the whole crop moves. */
data class Grip(
    val left: Boolean = false,
    val top: Boolean = false,
    val right: Boolean = false,
    val bottom: Boolean = false,
) {
    val whole get() = !left && !top && !right && !bottom

    companion object {
        /** What a finger landing on [spot] takes hold of, or null if it is too far from the crop. */
        fun at(spot: Spot, crop: Area, reach: Float): Grip? {
            // On a small crop the reach of opposite sides would overlap and leave no middle to move.
            val x = min(reach, crop.width / 3)
            val y = min(reach, crop.height / 3)
            val near = Area(crop.left - reach, crop.top - reach, crop.right + reach, crop.bottom + reach)
            if (spot !in near) return null
            return Grip(
                left = spot.x < crop.left + x,
                top = spot.y < crop.top + y,
                right = spot.x > crop.right - x,
                bottom = spot.y > crop.bottom - y,
            )
        }
    }
}

/** The crop after a finger holding [grip] moved by [dx] and [dy], kept inside the picture. */
fun Area.dragged(grip: Grip, dx: Float, dy: Float, picture: Area, smallest: Float): Area {
    if (grip.whole) {
        val x = dx.coerceIn(picture.left - left, picture.right - right)
        val y = dy.coerceIn(picture.top - top, picture.bottom - bottom)
        return Area(left + x, top + y, right + x, bottom + y)
    }
    val minWidth = min(smallest, width)
    val minHeight = min(smallest, height)
    return Area(
        if (grip.left) (left + dx).coerceIn(picture.left, right - minWidth) else left,
        if (grip.top) (top + dy).coerceIn(picture.top, bottom - minHeight) else top,
        if (grip.right) (right + dx).coerceIn(left + minWidth, picture.right) else right,
        if (grip.bottom) (bottom + dy).coerceIn(top + minHeight, picture.bottom) else bottom,
    )
}

/** Leaves out points closer than [gap] to the one before, which add work but no shape. */
fun List<Spot>.with(spot: Spot, gap: Float): List<Spot> {
    val last = lastOrNull() ?: return listOf(spot)
    return if (abs(last.x - spot.x) < gap && abs(last.y - spot.y) < gap) this else this + spot
}

/** Every step so far, for undo and redo. */
data class History<T>(
    val current: T,
    private val before: List<T> = emptyList(),
    private val after: List<T> = emptyList(),
) {
    val canUndo get() = before.isNotEmpty()
    val canRedo get() = after.isNotEmpty()

    fun then(next: T) = if (next == current) this else History(next, before + current)

    fun undone() = if (canUndo) History(before.last(), before.dropLast(1), after + current) else this

    fun redone() = if (canRedo) History(after.last(), before + current, after.dropLast(1)) else this
}

/** The name for an edited copy, next to the original's in any list sorted by name. */
fun editedName(original: String?, extension: String): String {
    val base = original?.substringBeforeLast('.')?.removeSuffix(EDITED)?.ifBlank { null } ?: "Picture"
    return "$base$EDITED.$extension"
}

private const val EDITED = "-edited"
