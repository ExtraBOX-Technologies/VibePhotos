package tech.extrabox.vibephotos.clean

import java.io.ByteArrayOutputStream
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import java.util.Locale
import java.util.SortedMap
import kotlin.math.abs
import kotlin.math.roundToInt

/** The few details of a photo that others need to show it the right way up and in the right place in time. */
internal class Kept(private val taken: Long? = null) {
    private var orientation = 1
    private val dates = sortedMapOf<Int, String>()

    /** Takes what is worth keeping from a block of Exif, with or without its name in front. Damaged ones have nothing. */
    fun readExif(block: ByteArray) {
        val start = if (String(block, 0, minOf(4, block.size), Charsets.ISO_8859_1) == "Exif") 6 else 0
        try {
            val exif = Tiff(block, start)
            val main = exif.directory(exif.u32(4))
            main[ORIENTATION]?.let { exif.u16(it + 8) }?.takeIf { it in 2..8 && orientation == 1 }?.let { orientation = it }
            val inner = main[EXIF]?.let { exif.directory(exif.u32(it + 8)) }.orEmpty()
            val texts = main.filterKeys { it == CHANGED } + inner.filterKeys { it in DATES }
            for ((tag, at) in texts) {
                exif.text(at)?.takeIf { it.isNotBlank() && it.all(DATE_LETTERS::contains) }?.let { dates.putIfAbsent(tag, it) }
            }
        } catch (_: IndexOutOfBoundsException) {
            // Whatever was found so far is all there is.
        }
    }

    /** Some programs only note the date here. */
    fun readXmp(text: String) {
        if (TAKEN in dates) return
        val (date, time, zone) = XMP_DATE.find(text)?.destructured ?: return
        dates[TAKEN] = date.replace('-', ':') + " " + if (time.length == 5) "$time:00" else time
        if (zone.isNotEmpty()) dates.putIfAbsent(TAKEN_ZONE, if (zone == "Z") "+00:00" else zone)
    }

    /**
     * What helps other phones to file the photo under the right day. Android only goes by a date that
     * has its time zone with it, and some programs only look at the other date.
     */
    private fun helpful(): Map<Int, String> {
        val local = dates[TAKEN] ?: return emptyMap()
        val zone = taken?.takeIf { TAKEN_ZONE !in dates }?.let {
            try {
                val minutes = (LocalDateTime.parse(local, WRITTEN).toEpochSecond(ZoneOffset.UTC) - it / 1000) / 60.0
                // Zones are whole quarters of an hour. Anything else means that the two dates have nothing in common.
                minutes.roundToInt().takeIf { whole -> abs(minutes - whole) < 0.1 && whole % 15 == 0 && abs(whole) <= 14 * 60 }
            } catch (_: DateTimeParseException) {
                null
            }
        }
        return buildMap {
            if (CHANGED !in dates) put(CHANGED, local)
            if (zone != null) put(TAKEN_ZONE, "%s%02d:%02d".format(Locale.ROOT, if (zone < 0) "-" else "+", abs(zone) / 60, abs(zone) % 60))
        }
    }

    /**
     * A new block with only this in it, or null if there is nothing to say. It does not have its name
     * in front. If there is only room for [most] bytes, it makes do with what was there before.
     */
    fun exif(most: Long = Long.MAX_VALUE): ByteArray? {
        if (orientation == 1 && dates.isEmpty()) return null
        return write((dates + helpful()).toSortedMap()).takeIf { it.size <= most } ?: write(dates)
    }

    private fun write(dates: SortedMap<Int, String>): ByteArray {
        val out = ByteArrayOutputStream()
        fun u16(value: Int) = repeat(2) { out.write(value shr (8 * (1 - it))) }
        fun u32(value: Int) = repeat(4) { out.write(value shr (8 * (3 - it))) }
        val main = ArrayList<Pair<Int, String?>>()
        val inner = dates.filterKeys { it != CHANGED }.toList()
        if (orientation != 1) main += ORIENTATION to null
        dates[CHANGED]?.let { main += CHANGED to it }
        if (inner.isNotEmpty()) main += EXIF to null

        val innerAt = 8 + 2 + 12 * main.size + 4
        var textAt = innerAt + if (inner.isEmpty()) 0 else 2 + 12 * inner.size + 4
        val texts = ByteArrayOutputStream()
        fun entry(tag: Int, text: String?) {
            u16(tag)
            when {
                tag == ORIENTATION -> { u16(3); u32(1); u16(orientation); u16(0) }
                tag == EXIF -> { u16(4); u32(1); u32(innerAt) }
                else -> {
                    val bytes = text.orEmpty().toByteArray(Charsets.US_ASCII) + 0
                    u16(2)
                    u32(bytes.size)
                    if (bytes.size <= 4) {
                        out.write(bytes.copyOf(4))
                    } else {
                        u32(textAt)
                        val even = bytes.copyOf(bytes.size + bytes.size % 2)
                        texts.write(even)
                        textAt += even.size
                    }
                }
            }
        }
        out.write("MM".toByteArray())
        u16(42)
        u32(8)
        u16(main.size)
        main.forEach { (tag, text) -> entry(tag, text) }
        u32(0)
        if (inner.isNotEmpty()) {
            u16(inner.size)
            inner.forEach { (tag, text) -> entry(tag, text) }
            u32(0)
        }
        texts.writeTo(out)
        return out.toByteArray()
    }

    private class Tiff(private val block: ByteArray, private val start: Int) {
        private val reversed = block[start] == 'I'.code.toByte()

        fun u16(at: Int): Int = byte(at + if (reversed) 1 else 0) shl 8 or byte(at + if (reversed) 0 else 1)

        fun u32(at: Int): Int = if (reversed) u16(at + 2) shl 16 or u16(at) else u16(at) shl 16 or u16(at + 2)

        private fun byte(at: Int) = block[start + at].toInt() and 0xFF

        /** Where each entry is, by its tag. */
        fun directory(at: Int): Map<Int, Int> = (0 until u16(at)).associate { u16(at + 2 + 12 * it) to at + 2 + 12 * it }

        fun text(entry: Int): String? {
            val count = u32(entry + 4)
            if (u16(entry + 2) != 2 || count !in 1..40) return null
            val from = if (count <= 4) entry + 8 else u32(entry + 8)
            return String(CharArray(count) { byte(from + it).toChar() }).substringBefore('\u0000')
        }
    }

    private companion object {
        const val ORIENTATION = 0x0112
        const val CHANGED = 0x0132
        const val EXIF = 0x8769
        const val TAKEN = 0x9003
        const val TAKEN_ZONE = 0x9011

        /** Taken and stored on a computer, their time zones, and their fractions of a second. */
        val DATES = setOf(TAKEN, 0x9004, 0x9010, TAKEN_ZONE, 0x9012, 0x9290, 0x9291, 0x9292)

        val WRITTEN: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy:MM:dd HH:mm:ss", Locale.ROOT)

        /** Nothing else can hide in a date. */
        const val DATE_LETTERS = "0123456789:+-. Z"

        val XMP_DATE = Regex(
            "(?:exif:DateTimeOriginal|photoshop:DateCreated|xmp:CreateDate)(?:=[\"']|>)" +
                "(\\d{4}-\\d\\d-\\d\\d)T(\\d\\d:\\d\\d(?::\\d\\d)?)(?:\\.\\d+)?(Z|[+-]\\d\\d:\\d\\d)?",
        )
    }
}
