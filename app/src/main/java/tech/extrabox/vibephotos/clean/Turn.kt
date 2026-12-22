package tech.extrabox.vibephotos.clean

import java.nio.ByteBuffer
import java.nio.channels.FileChannel

/**
 * Turns a photo or video by changing the few bytes in it that say which way is up, so that nothing
 * is compressed again and nothing else changes. False if this file has no such bytes; it is then as
 * it was. The same file is opened twice, once for each direction.
 */
fun turnInPlace(input: FileChannel, output: FileChannel, quarterTurns: Int): Boolean {
    val source = Source(input)
    val changes = try {
        when {
            source.size > 4 && source.u16(0) == 0xFFD8 -> turnedJpeg(source, quarterTurns)
            source.size > 12 && source.text(4, 4) == "ftyp" -> turnedBoxes(source, quarterTurns)
            else -> null
        }
    } catch (_: NotCleanable) {
        null
    }
    changes?.forEach { (at, bytes) ->
        val buffer = ByteBuffer.wrap(bytes)
        while (buffer.hasRemaining()) output.write(buffer, at + buffer.position())
    }
    return changes != null
}

private fun turnedJpeg(source: Source, turns: Int): List<Pair<Long, ByteArray>>? {
    var at = 2L
    while (source.byte(at) == 0xFF && source.byte(at + 1) in 0xC0..0xFE && source.byte(at + 1) != 0xDA) {
        if (source.byte(at + 1) == 0xE1 && source.text(at + 4, 6) == "Exif\u0000\u0000") {
            return turnedExif(source, at + 10, turns)?.let(::listOf)
        }
        at += 2 + source.u16(at + 2)
    }
    return null
}

/** The change to details that begin at [start], if they say which way is up and, where that is known, are right about it. */
internal fun turnedExif(source: Source, start: Long, turns: Int, right: Int? = null): Pair<Long, ByteArray>? {
    val reversed = source.byte(start) == 'I'.code
    fun u16(from: Long) = source.u16(start + from).let { if (reversed) (it and 0xFF shl 8) or (it shr 8) else it }
    val list = if (reversed) source.u32Reversed(start + 4) else source.u32(start + 4)
    val entry = (0 until u16(list)).map { list + 2 + 12 * it }.find { u16(it) == 0x0112 && u16(it + 2) == 3 } ?: return null
    val now = u16(entry + 8)
    if (right != null && now != right) return null
    // Each row goes round clockwise. The second one is for mirrored pictures.
    val round = listOf(listOf(1, 6, 3, 8), listOf(2, 7, 4, 5)).find { now in it } ?: listOf(1, 6, 3, 8)
    val next = round[(round.indexOf(now).coerceAtLeast(0) + turns) % 4].toByte()
    return start + entry + 8 to if (reversed) byteArrayOf(next, 0) else byteArrayOf(0, next)
}
