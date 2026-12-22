package tech.extrabox.vibephotos.clean

import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.channels.FileChannel

/**
 * A photo or video without its details: the camera, the place, comments, hidden previews and so on.
 * What stays is what others need to show it and put it in order: which way is up, the colour
 * profile, and when it was taken. The picture itself is never compressed again.
 *
 * It is made of stretches of the original with new bytes in between, so nothing has to be copied.
 */
class Clean internal constructor(
    private val parts: List<Part>,
    /** Whether there was anything to remove. */
    val found: Boolean,
) {
    val size = parts.sumOf { it.length }
    private var originalSize = 0L

    /** Reads the clean version from the [original], which is closed along with it. */
    fun open(original: FileChannel): InputStream {
        if (original.size() != originalSize) throw IOException("The file has changed")
        return PartStream(original, parts)
    }

    companion object {
        /**
         * Works out how to clean a file, going by what is in it and not by its name. Null if it is not a
         * kind we know. [taken] is when it was taken, if that is known, in milliseconds since 1970.
         */
        fun of(original: FileChannel, taken: Long? = null): Clean? {
            val source = Source(original, taken)
            return of(source)?.also { it.originalSize = source.size }
        }

        private fun of(source: Source): Clean? {
            fun starts(vararg bytes: Int) = source.size > bytes.size && bytes.indices.all { source.byte(it.toLong()) == bytes[it] }
            return when {
                starts(0xFF, 0xD8, 0xFF) -> cleanJpeg(source)
                starts(0x89, 0x50, 0x4E, 0x47) -> cleanPng(source)
                source.size > 12 && source.text(0, 4) == "RIFF" && source.text(8, 4) == "WEBP" -> cleanWebP(source)
                source.size > 13 && source.text(0, 4) == "GIF8" -> cleanGif(source)
                // Has no room for details.
                starts(0x42, 0x4D) -> Clean(listOf(Part.Original(0, source.size)), found = false)
                source.size > 12 && source.text(4, 4) in setOf("ftyp", "moov", "mdat", "wide", "free", "skip") -> cleanBoxes(source)
                starts(0x1A, 0x45, 0xDF, 0xA3) -> cleanMatroska(source)
                else -> null
            }
        }
    }
}

/** The details of this file cannot be removed with certainty. */
class NotCleanable(reason: String) : IOException(reason)

internal sealed class Part(val length: Long) {
    class Original(val from: Long, length: Long) : Part(length)

    class New(val bytes: ByteArray) : Part(bytes.size.toLong())

    class Blank(length: Long) : Part(length)
}

private class PartStream(private val original: FileChannel, private val parts: List<Part>) : InputStream() {
    private var index = 0
    private var done = 0L

    override fun read(): Int {
        val one = ByteArray(1)
        return if (read(one, 0, 1) < 0) -1 else one[0].toInt() and 0xFF
    }

    override fun read(target: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        while (index < parts.size && done == parts[index].length) {
            index++
            done = 0
        }
        val part = parts.getOrNull(index) ?: return -1
        val count = minOf(length.toLong(), part.length - done).toInt()
        val got = when (part) {
            is Part.New -> count.also { part.bytes.copyInto(target, offset, done.toInt(), done.toInt() + it) }
            is Part.Blank -> count.also { target.fill(0, offset, offset + it) }
            is Part.Original -> original.read(ByteBuffer.wrap(target, offset, count), part.from + done)
        }
        if (got <= 0) throw IOException("The file changed while it was read")
        done += got
        return got
    }

    override fun close() = original.close()
}

/** Reads anywhere in a file, a stretch at a time. */
internal class Source(private val channel: FileChannel, val taken: Long? = null) {
    val size = channel.size()
    private val window = ByteArray(64 * 1024)
    private var start = 0L
    private var filled = 0

    fun byte(at: Long): Int {
        if (at < start || at >= start + filled) load(at)
        return window[(at - start).toInt()].toInt() and 0xFF
    }

    private fun load(at: Long) {
        if (at < 0 || at >= size) throw NotCleanable("Ends too early")
        start = at
        filled = 0
        while (filled < window.size) {
            val got = channel.read(ByteBuffer.wrap(window, filled, window.size - filled), at + filled)
            if (got <= 0) break
            filled += got
        }
        if (filled == 0) throw NotCleanable("Ends too early")
    }

    fun number(at: Long, bytes: Int): Long {
        var value = 0L
        repeat(bytes) { value = value shl 8 or byte(at + it).toLong() }
        return value
    }

    fun u16(at: Long) = number(at, 2).toInt()

    fun u32(at: Long) = number(at, 4)

    /** The same with the last byte first. */
    fun u32Reversed(at: Long) = Integer.reverseBytes(u32(at).toInt()).toLong() and 0xFFFFFFFFL

    fun bytes(at: Long, count: Long): ByteArray {
        if (count !in 0..MOST || at + count > size) throw NotCleanable("Ends too early")
        return ByteArray(count.toInt()) { byte(at + it).toByte() }
    }

    fun text(at: Long, count: Int) = String(bytes(at, count.toLong()), Charsets.ISO_8859_1)

    fun isBlank(from: Long, to: Long) = (from until to).all { byte(it) == 0 }

    private companion object {
        /** No detail worth reading is larger. */
        const val MOST = 32L * 1024 * 1024
    }
}

/** For kinds of files whose parts can simply be left out. */
internal class Pieces {
    private val parts = ArrayList<Part>()
    var found = false

    fun keep(from: Long, to: Long) {
        val last = parts.lastOrNull()
        if (last is Part.Original && last.from + last.length == from) {
            parts[parts.lastIndex] = Part.Original(last.from, to - last.from)
        } else if (to > from) {
            parts += Part.Original(from, to - from)
        }
    }

    fun add(bytes: ByteArray) {
        parts += Part.New(bytes)
    }

    fun append(rest: Pieces) {
        parts += rest.parts
    }

    fun done() = Clean(parts, found)
}

/** For kinds of files that point into themselves, where everything has to stay in its place. */
internal class Patches(private val source: Source) {
    private class Patch(val from: Long, val length: Long, val bytes: ByteArray?)

    private val patches = ArrayList<Patch>()
    var found = false

    fun write(at: Long, bytes: ByteArray) {
        patches += Patch(at, bytes.size.toLong(), bytes)
    }

    fun blank(from: Long, to: Long) {
        if (to > from) patches += Patch(from, to - from, null)
    }

    /** Everything up to [end], with the patches in place. */
    fun done(end: Long = source.size): Clean {
        val parts = ArrayList<Part>()
        var at = 0L
        for (patch in patches.sortedBy { it.from }) {
            if (patch.from >= end) break
            if (patch.from < at && patch.bytes != null) throw NotCleanable("Parts overlap")
            val from = maxOf(patch.from, at)
            val length = patch.from + patch.length - from
            if (length <= 0) continue
            if (from > at) parts += Part.Original(at, from - at)
            parts += patch.bytes?.let { Part.New(it) } ?: Part.Blank(length)
            at = from + length
        }
        if (at > end) throw NotCleanable("Parts overlap")
        if (at < end) parts += Part.Original(at, end - at)
        return Clean(parts, found)
    }
}
