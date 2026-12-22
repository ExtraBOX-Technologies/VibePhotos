package tech.extrabox.vibephotos.edit

import kotlin.math.min

/** The part of a video to keep, in milliseconds, and how far to turn it. */
data class Clip(
    val start: Long,
    val end: Long,
    /** Quarter turns clockwise. */
    val turns: Int = 0,
) {
    val length get() = end - start

    fun turned() = copy(turns = (turns + 1) % 4)

    /** Whether that is all that was done to a video of this length. */
    fun onlyTurned(video: Long) = turns != 0 && start == 0L && end == video

    /** Never ends up shorter than [SHORTEST], or than the video itself if that is less. */
    fun startingAt(time: Long) = copy(start = time.coerceIn(0, (end - SHORTEST).coerceAtLeast(0)))

    fun endingAt(time: Long, video: Long) = copy(end = time.coerceIn(min(start + SHORTEST, video), video))

    companion object {
        const val SHORTEST = 300L
    }
}

/** `1:04.3`, with tenths so that small changes to a cut can be seen. */
fun preciseTime(ms: Long): String {
    val tenths = ms / 100
    return "%d:%02d.%d".format(tenths / 600, tenths / 10 % 60, tenths % 10)
}
