package tech.extrabox.vibephotos.edit

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Discarding deletes only these, so nothing else may ever count as one. */
class NewScreenshotTest {
    private val now = 1_800_000_000_000L

    private fun isNew(folder: String?, secondsAgo: Long) = isNewScreenshot(folder, now - secondsAgo * 1000, now)

    @Test
    fun onlyScreenshotsJustTakenCount() {
        assertTrue(isNew("Pictures/Screenshots/", 3))
        assertTrue(isNew("DCIM/Screenshots/", 60))
        assertFalse(isNew("Pictures/Screenshots/", 3600))
        assertFalse(isNew("Pictures/Screenshots/", -60))
    }

    @Test
    fun otherPicturesNeverCount() {
        assertFalse(isNew("DCIM/Camera/", 3))
        assertFalse(isNew("Pictures/", 3))
        assertFalse(isNew(null, 3))
    }
}
