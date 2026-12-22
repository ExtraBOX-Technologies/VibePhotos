package tech.extrabox.vibephotos.clean

import java.io.File
import java.io.RandomAccessFile
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TurnTest {
    private fun big(value: Int, size: Int = 4) = ByteArray(size) { (value shr (8 * (size - 1 - it))).toByte() }

    private fun box(type: String, vararg content: ByteArray): ByteArray {
        val all = content.fold(ByteArray(0), ByteArray::plus)
        return big(all.size + 8) + type.toByteArray() + all
    }

    private fun turn(original: ByteArray, turns: Int): ByteArray? {
        val file = File.createTempFile("turn", null)
        try {
            file.writeBytes(original)
            val done = RandomAccessFile(file, "rw").use { turnInPlace(it.channel, it.channel, turns) }
            if (!done) assertArrayEquals(original, file.readBytes())
            return if (done) file.readBytes() else null
        } finally {
            file.delete()
        }
    }

    private fun jpeg(orientation: Int, reversed: Boolean): ByteArray {
        fun number(value: Int, size: Int) = big(value, size).let { if (reversed) it.reversedArray() else it }
        val exif = (if (reversed) "II" else "MM").toByteArray() + number(42, 2) + number(8, 4) + number(1, 2) +
            number(0x0112, 2) + number(3, 2) + number(1, 4) + number(orientation, 2) + ByteArray(2) + ByteArray(4)
        return big(0xFFD8FFE1.toInt()) + big(exif.size + 8, 2) + "Exif\u0000\u0000".toByteArray() + exif + big(0xFFDA, 2) + ByteArray(20)
    }

    @Test
    fun `a jpeg changes in one place only`() {
        for (reversed in listOf(true, false)) {
            assertArrayEquals(jpeg(6, reversed), turn(jpeg(1, reversed), 1))
            assertArrayEquals(jpeg(8, reversed), turn(jpeg(6, reversed), 2))
            assertArrayEquals(jpeg(1, reversed), turn(jpeg(8, reversed), 1))
            assertArrayEquals(jpeg(2, reversed), turn(jpeg(5, reversed), 1))
        }
        assertNull(turn(big(0xFFD8FFDA.toInt()) + ByteArray(20), 1))
        assertNull(turn("not a picture at all".toByteArray(), 1))
    }

    private fun video(vararg matrix: Int): ByteArray {
        val track = box(
            "trak",
            box("tkhd", ByteArray(40), *matrix.map { big(it) }.toTypedArray(), big(1920 shl 16), big(1080 shl 16)),
            box("mdia", box("hdlr", ByteArray(8), "vide".toByteArray(), ByteArray(13))),
        )
        return box("ftyp", "mp42".toByteArray(), big(0)) + box("mdat", ByteArray(8)) + box("moov", track)
    }

    @Test
    fun `a video goes all the way round`() {
        val one = 0x10000
        val w = 1 shl 30
        val upright = video(one, 0, 0, 0, one, 0, 0, 0, w)
        val quarter = turn(upright, 1)!!
        // Clockwise, and moved right by its height to stay in view.
        assertArrayEquals(video(0, one, 0, -one, 0, 0, 1080 shl 16, 0, w), quarter)
        assertArrayEquals(video(-one, 0, 0, 0, -one, 0, 1920 shl 16, 1080 shl 16, w), turn(quarter, 1))
        assertArrayEquals(video(0, -one, 0, one, 0, 0, 0, 1920 shl 16, w), turn(upright, 3))
        assertArrayEquals(upright, turn(quarter, 3))
        assertNull(turn(video(one / 2, one / 2, 0, -one / 2, one / 2, 0, 0, 0, w), 1))
    }

    @Test
    fun `only videos that are just turned count as such`() {
        val whole = tech.extrabox.vibephotos.edit.Clip(0, 5000)
        assertTrue(whole.turned().onlyTurned(5000))
        assertFalse(whole.onlyTurned(5000))
        assertFalse(whole.turned().startingAt(1000).onlyTurned(5000))
        assertEquals(0, whole.turned().turned().turned().turned().turns)
    }
}
