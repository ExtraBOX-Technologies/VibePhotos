package tech.extrabox.vibephotos.clean

import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.CRC32
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class CleanTest {
    private val secret = "SECRET"
    private val date = "2025:07:04 10:20:30"

    // region Making files

    private fun bytes(vararg values: Int) = values.map { it.toByte() }.toByteArray()

    private fun big(value: Int, size: Int = 4) = ByteArray(size) { (value shr (8 * (size - 1 - it))).toByte() }

    private fun box(type: String, vararg content: ByteArray): ByteArray {
        val all = content.fold(ByteArray(0), ByteArray::plus)
        return big(all.size + 8) + type.toByteArray() + all
    }

    /** Exif with a camera, the date, and the orientation, the last byte of each number first as most cameras do. */
    private fun exif(orientation: Int): ByteArray {
        val out = ByteArrayOutputStream()
        fun u16(value: Int) = out.write(big(value, 2).reversedArray())
        fun u32(value: Int) = out.write(big(value).reversedArray())
        fun entry(tag: Int, type: Int, count: Int, value: Int) { u16(tag); u16(type); u32(count); u32(value) }
        out.write("II".toByteArray()); u16(42); u32(8)
        u16(3)
        entry(0x010F, 2, 7, 68)
        entry(0x0112, 3, 1, orientation)
        entry(0x8769, 4, 1, 50)
        u32(0)
        u16(1)
        entry(0x9003, 2, 20, 75)
        u32(0)
        out.write("$secret\u0000$date\u0000".toByteArray())
        return out.toByteArray()
    }

    private fun clean(original: ByteArray): Pair<Clean?, ByteArray> {
        val file = File.createTempFile("clean", null)
        try {
            file.writeBytes(original)
            val clean = file.inputStream().channel.use(Clean::of) ?: return null to original
            val result = clean.open(file.inputStream().channel).use { it.readBytes() }
            assertEquals(clean.size, result.size.toLong())
            return clean to result
        } finally {
            file.delete()
        }
    }

    private fun ByteArray.has(text: String) = String(this, Charsets.ISO_8859_1).contains(text)

    private fun orientationIn(block: ByteArray) = Kept().apply { readExif(block) }.exif()

    // endregion

    private fun segment(kind: Int, content: ByteArray) = bytes(0xFF, kind) + big(content.size + 2, 2) + content

    private val scan = segment(0xDA, bytes(1, 2, 3)) + bytes(1, 0xFF, 0, 2, 0xFF, 0xD0, 3)

    @Test
    fun `jpeg keeps the picture, the colours, the date and which way is up`() {
        val colours = segment(0xE2, "ICC_PROFILE\u0000colours".toByteArray())
        val tables = segment(0xDB, ByteArray(65))
        val original = bytes(0xFF, 0xD8) +
            segment(0xE0, "JFIF\u0000".toByteArray() + bytes(1, 1, 0, 0, 1, 0, 1, 1, 1, 9, 9, 9)) +
            segment(0xE1, "Exif\u0000\u0000".toByteArray() + exif(6)) +
            segment(0xE1, "http://ns.adobe.com/xap/1.0/\u0000$secret".toByteArray()) +
            segment(0xED, "Photoshop 3.0\u0000$secret".toByteArray()) + colours + segment(0xFE, secret.toByteArray()) +
            tables + scan + tables + scan + bytes(0xFF, 0xD9) + secret.toByteArray()
        val (clean, result) = clean(original)
        assertTrue(clean!!.found)
        assertFalse(result.has(secret))
        assertTrue(result.has(date))
        assertTrue(result.has("colours"))
        val end = String(tables + scan + tables + scan + bytes(0xFF, 0xD9), Charsets.ISO_8859_1)
        assertTrue(String(result, Charsets.ISO_8859_1).endsWith(end))
        assertArrayEquals(orientationIn(exif(6)), exifIn(result))
        // Doing it again changes nothing more.
        assertArrayEquals(result, clean(result).second)
    }

    /** The first block of Exif, without its name. */
    private fun exifIn(jpeg: ByteArray): ByteArray {
        val at = String(jpeg, Charsets.ISO_8859_1).indexOf("Exif\u0000\u0000")
        val length = (jpeg[at - 2].toInt() and 0xFF shl 8) + (jpeg[at - 1].toInt() and 0xFF)
        return jpeg.copyOfRange(at + 6, at - 2 + length)
    }

    @Test
    fun `jpeg without details is left as it is`() {
        val original = bytes(0xFF, 0xD8) + segment(0xDB, ByteArray(65)) + scan + bytes(0xFF, 0xD9)
        val (clean, result) = clean(original)
        assertFalse(clean!!.found)
        assertArrayEquals(original, result)
    }

    @Test
    fun `png keeps the date in its own words too`() {
        fun chunk(kind: String, content: ByteArray): ByteArray {
            val named = kind.toByteArray() + content
            return big(content.size) + named + big(CRC32().apply { update(named) }.value.toInt())
        }
        val start = bytes(0x89, 0x50, 0x4E, 0x47, 13, 10, 26, 10) + chunk("IHDR", ByteArray(13))
        val time = chunk("tEXt", "Creation Time\u00002025".toByteArray())
        val picture = chunk("IDAT", bytes(1, 2, 3)) + chunk("IEND", ByteArray(0))
        val original = start + chunk("eXIf", exif(1)) + chunk("tEXt", "Software\u0000$secret".toByteArray()) + time +
            chunk("iTXt", "XML:com.adobe.xmp\u0000$secret".toByteArray()) + picture + secret.toByteArray()
        assertArrayEquals(start + chunk("eXIf", orientationIn(exif(1))!!) + time + picture, clean(original).second)
    }

    @Test
    fun `webp says what is left in it`() {
        fun chunk(kind: String, content: ByteArray) =
            kind.toByteArray() + big(content.size).reversedArray() + content + ByteArray(content.size % 2)
        fun file(vararg chunks: ByteArray) = chunks.fold(ByteArray(0), ByteArray::plus)
            .let { "RIFF".toByteArray() + big(it.size + 4).reversedArray() + "WEBP".toByteArray() + it }
        val picture = chunk("VP8L", bytes(1, 2, 3))
        val original = file(chunk("VP8X", bytes(0x0C) + ByteArray(9)), picture, chunk("EXIF", exif(1)), chunk("XMP ", secret.toByteArray()))
        val wanted = file(chunk("VP8X", bytes(0x08) + ByteArray(9)), picture, chunk("EXIF", orientationIn(exif(1))!!))
        assertArrayEquals(wanted, clean(original).second)
    }

    @Test
    fun `gif keeps moving`() {
        val start = "GIF89a".toByteArray() + bytes(1, 0, 1, 0, 0x80, 0, 0) + ByteArray(6)
        val loop = bytes(0x21, 0xFF, 11) + "NETSCAPE2.0".toByteArray() + bytes(3, 1, 0, 0, 0)
        val comment = bytes(0x21, 0xFE, 6) + secret.toByteArray() + bytes(0)
        val picture = bytes(0x21, 0xF9, 4, 0, 5, 0, 0, 0, 0x2C) + ByteArray(9) + bytes(2, 2, 1, 1, 0)
        val (clean, result) = clean(start + loop + comment + picture + bytes(0x3B))
        assertTrue(clean!!.found)
        assertArrayEquals(start + loop + picture + bytes(0x3B), result)
    }

    private fun track(kind: String, sample: Int, size: Int, extra: ByteArray = ByteArray(0)) = box(
        "trak",
        box("tkhd", ByteArray(4), big(77), ByteArray(76)),
        box(
            "mdia",
            box("mdhd", ByteArray(24)),
            box("hdlr", ByteArray(8), kind.toByteArray(), ByteArray(12), "$secret\u0000".toByteArray()),
            box(
                "minf",
                box(
                    "stbl",
                    box("stsd", ByteArray(4), big(0)),
                    box("stsz", ByteArray(4), big(size), big(1)),
                    box("stsc", ByteArray(4), big(1), big(1), big(1), big(1)),
                    box("stco", ByteArray(4), big(1), big(sample)),
                ),
            ),
        ),
        extra,
    )

    private fun video(vararg inMovie: ByteArray) = box("ftyp", "mp42".toByteArray(), big(0)) +
        box("mdat", "PICTURES".toByteArray(), "$secret--".toByteArray()) +
        box("moov", box("mvhd", ByteArray(4), big(77), ByteArray(92)), track("vide", 24, 8, box("udta", secret.toByteArray())), *inMovie)

    @Test
    fun `mp4 stays the same length and loses tracks that are not shown`() {
        val original = video(track("meta", 32, 8), box("udta", box("name", secret.toByteArray()))) + box("uuid", secret.toByteArray())
        val (clean, result) = clean(original)
        assertTrue(clean!!.found)
        assertFalse(result.has(secret))
        assertTrue(result.has("PICTURES"))
        // Only what comes after everything needed is cut off.
        assertEquals(original.size - 14, result.size)
        assertTrue(String(result, Charsets.ISO_8859_1).contains("mvhd\u0000\u0000\u0000\u0000" + String(big(77), Charsets.ISO_8859_1)))
        assertArrayEquals(result, clean(result).second)
    }

    @Test
    fun `mov keeps when it was recorded`() {
        val names = listOf("com.apple.quicktime.make", "com.apple.quicktime.creationdate")
        fun value(index: Int, text: String) = big(16 + 8 + text.length) + big(index) +
            big(16 + text.length) + "data".toByteArray() + big(1) + big(0) + text.toByteArray()
        val meta = box(
            "meta",
            box("hdlr", ByteArray(8), "mdta".toByteArray(), ByteArray(13)),
            box("keys", ByteArray(4), big(2), *names.map { box("mdta", it.toByteArray()) }.toTypedArray()),
            box("ilst", value(1, secret), value(2, "2025-07-04T10:20:30+0200")),
        )
        val original = video(meta).also { it[String(it, Charsets.ISO_8859_1).indexOf("--")] = 0 }
        val (_, result) = clean(original)
        assertEquals(original.size, result.size)
        assertTrue(result.has("2025-07-04T10:20:30+0200"))
        assertFalse(result.has("quicktime.make"))
        assertArrayEquals(result, clean(result).second)
    }

    @Test
    fun `heic keeps the picture and loses its preview`() {
        fun entry(id: Int, type: String) = box("infe", bytes(2, 0, 0, 0), big(id, 2), big(0, 2), type.toByteArray(), bytes(0))
        fun file(at: Int): ByteArray {
            val lengths = listOf(8, exif(3).size + 10, 6)
            var next = at
            val places = lengths.mapIndexed { index, length ->
                big(index + 1, 2) + big(0, 2) + big(1, 2) + big(next).also { next += length } + big(length)
            }.fold(ByteArray(0), ByteArray::plus)
            return box("ftyp", "heic".toByteArray(), big(0)) + box(
                "meta",
                ByteArray(4),
                box("hdlr", ByteArray(8), "pict".toByteArray(), ByteArray(12), "$secret\u0000".toByteArray()),
                box("iloc", ByteArray(4), bytes(0x44, 0), big(3, 2), places),
                box("iinf", ByteArray(4), big(3, 2), entry(1, "hvc1"), entry(2, "Exif"), entry(3, "hvc1")),
                box("iref", ByteArray(4), box("thmb", big(3, 2), big(1, 2), big(1, 2))),
            ) + box("mdat", "PICTURES".toByteArray(), big(6), "Exif\u0000\u0000".toByteArray(), exif(3), secret.toByteArray())
        }
        val original = file(String(file(0), Charsets.ISO_8859_1).indexOf("PICTURES"))
        val (clean, result) = clean(original)
        assertTrue(clean!!.found)
        assertEquals(original.size, result.size)
        assertTrue(result.has("PICTURES"))
        assertTrue(result.has(date))
        assertFalse(result.has(secret))
        assertFalse(result.has("thmb"))
    }

    @Test
    fun `webm loses its notes`() {
        fun element(id: Int, idSize: Int, vararg content: ByteArray): ByteArray {
            val all = content.fold(ByteArray(0), ByteArray::plus)
            return big(id, idSize) + bytes(0x40 or (all.size shr 8), all.size and 0xFF) + all
        }
        val picture = element(0x1F43B675, 4, "PICTURES".toByteArray())
        val recorded = element(0x4461, 2, ByteArray(7), bytes(77))
        val original = element(0x1A45DFA3, 4, ByteArray(3)) + element(
            0x18538067, 4,
            element(0x1549A966, 4, recorded, element(0x7BA9, 2, secret.toByteArray()), element(0x5741, 2, secret.toByteArray())),
            element(0x1654AE6B, 4, element(0xAE, 1, element(0x83, 1, bytes(1)), element(0x536E, 2, secret.toByteArray()))),
            picture,
            element(0x1254C367, 4, secret.toByteArray()),
        )
        val (clean, result) = clean(original)
        assertTrue(clean!!.found)
        assertEquals(original.size, result.size)
        assertFalse(result.has(secret))
        val text = String(result, Charsets.ISO_8859_1)
        assertTrue(text.contains(String(picture, Charsets.ISO_8859_1)) && text.contains(String(recorded, Charsets.ISO_8859_1)))
    }

    @Test
    fun `damaged files are refused and other kinds are not ours`() {
        assertThrows(NotCleanable::class.java) { clean(bytes(0xFF, 0xD8, 0xFF, 0xE1, 0, 90, 1, 2, 3)) }
        assertThrows(NotCleanable::class.java) { clean(video().copyOf(40)) }
        assertNull(clean("%PDF-1.7 something".toByteArray()).first)
    }

    @Test
    fun `a missing time zone is worked out from when it was taken`() {
        fun zoneFor(taken: Long, block: ByteArray = exif(1)) =
            Regex("[+-]\\d\\d:\\d\\d").find(String(Kept(taken).apply { readExif(block) }.exif()!!, Charsets.ISO_8859_1))?.value
        // 10:20:30 on the clock in the photo was 8:20:30 in London without summer time.
        val utc = 1_751_617_230_000
        assertEquals("+02:00", zoneFor(utc))
        assertEquals("-03:30", zoneFor(utc + 19_800_000))
        assertEquals("+00:00", zoneFor(utc + 7_200_000))
        // Another day altogether says nothing about the zone.
        assertNull(zoneFor(utc + 100_000_000))
        assertNull(zoneFor(utc + 400_000))
    }

    @Test
    fun `the date can come from xmp`() {
        val kept = Kept().apply { readXmp("""<x xmp:CreateDate="2025-07-04T10:20:30.12+02:00"/>""") }
        val text = String(kept.exif()!!, Charsets.ISO_8859_1)
        assertTrue(text.contains(date) && text.contains("+02:00"))
    }
}
