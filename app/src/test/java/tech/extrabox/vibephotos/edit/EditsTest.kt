package tech.extrabox.vibephotos.edit

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EditsTest {
    private val picture = Area(0f, 0f, 1000f, 2000f)

    @Test
    fun cropStaysInsideThePictureAndNeverCollapses() {
        val crop = Area(100f, 100f, 900f, 1900f)
        assertEquals(Area(0f, 0f, 900f, 1900f), crop.dragged(Grip(left = true, top = true), -500f, -500f, picture, 50f))
        assertEquals(Area(850f, 100f, 900f, 1900f), crop.dragged(Grip(left = true), 5000f, 0f, picture, 50f))
        assertEquals(Area(100f, 100f, 900f, 150f), crop.dragged(Grip(bottom = true), 0f, -5000f, picture, 50f))
    }

    @Test
    fun movingTheWholeCropKeepsItsSize() {
        val crop = Area(100f, 100f, 300f, 400f)
        assertEquals(Area(800f, 0f, 1000f, 300f), crop.dragged(Grip(), 5000f, -5000f, picture, 50f))
    }

    @Test
    fun aFingerTakesTheNearestSideOrCorner() {
        val crop = Area(100f, 100f, 900f, 1900f)
        assertEquals(Grip(left = true, top = true), Grip.at(Spot(90f, 110f), crop, 60f))
        assertEquals(Grip(right = true), Grip.at(Spot(880f, 1000f), crop, 60f))
        assertTrue(Grip.at(Spot(500f, 1000f), crop, 60f)!!.whole)
        assertNull(Grip.at(Spot(500f, 1990f), crop, 60f))
    }

    @Test
    fun aSmallCropCanStillBeMoved() {
        val crop = Area(100f, 100f, 160f, 160f)
        assertTrue(Grip.at(Spot(130f, 130f), crop, 60f)!!.whole)
    }

    @Test
    fun fourTurnsAreNone() {
        assertEquals(Edits(), Edits().turned().turned().turned().turned())
    }

    @Test
    fun undoAndRedoStepThroughChanges() {
        val cover = Mark.Cover(Area(0f, 0f, 10f, 10f))
        val first = Edits().plus(cover)
        val history = History(Edits()).then(first).then(first.turned())
        assertEquals(first, history.undone().current)
        assertEquals(Edits(), history.undone().undone().current)
        assertFalse(history.undone().undone().canUndo)
        assertEquals(history.current, history.undone().undone().redone().redone().current)
        // A new change replaces what was undone.
        assertFalse(history.undone().then(Edits()).canRedo)
        // Letting go without changing anything is not a step.
        assertEquals(history, history.then(history.current))
    }

    @Test
    fun copiesAreNamedAfterTheOriginal() {
        assertEquals("Screenshot_1-edited.png", editedName("Screenshot_1.png", "png"))
        assertEquals("Screenshot_1-edited.png", editedName("Screenshot_1-edited.png", "png"))
        assertEquals("IMG_1-edited.jpg", editedName("IMG_1.heic", "jpg"))
        assertEquals("Picture-edited.png", editedName(null, "png"))
    }

    @Test
    fun copiesKeepTheFormatOfTheOriginal() {
        assertEquals(PictureFormat.Jpeg, PictureFormat.of("image/jpeg"))
        assertEquals(PictureFormat.Png, PictureFormat.of("image/png"))
        assertEquals(PictureFormat.WebP, PictureFormat.of("image/webp"))
        assertEquals(PictureFormat.Heic, PictureFormat.of("image/heif"))
        assertEquals(PictureFormat.Avif, PictureFormat.of("image/avif"))
        // Android can only read these.
        assertEquals(PictureFormat.Png, PictureFormat.of("image/x-adobe-dng"))
        assertEquals(PictureFormat.Png, PictureFormat.of("image/gif"))
    }

    @Test
    fun theExifPartIsFoundBehindOtherParts() {
        fun bytes(vararg values: Int) = ByteArray(values.size) { values[it].toByte() }
        val exif = "Exif".toByteArray() + bytes(0, 0, 77, 77, 9)
        val jpeg = bytes(0xFF, 0xD8, 0xFF, 0xE0, 0, 4, 1, 2, 0xFF, 0xE1, 0, exif.size + 2) + exif + bytes(0xFF, 0xDA, 0, 2, 5, 5, 5, 5, 5, 5)
        assertEquals(exif.toList(), exifIn(jpeg)?.toList())
        assertNull(exifIn(bytes(0xFF, 0xD8, 0xFF, 0xDA, 0, 2, 5, 5, 5, 5, 5, 5, 5, 5)))
    }
}
