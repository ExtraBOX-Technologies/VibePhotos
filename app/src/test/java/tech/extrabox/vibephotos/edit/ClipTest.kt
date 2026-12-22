package tech.extrabox.vibephotos.edit

import org.junit.Assert.assertEquals
import org.junit.Test

class ClipTest {
    private val clip = Clip(2_000, 8_000)

    @Test
    fun theEndsNeverMeetOrLeaveTheVideo() {
        assertEquals(0L, clip.startingAt(-500).start)
        assertEquals(8_000 - Clip.SHORTEST, clip.startingAt(9_000).start)
        assertEquals(10_000L, clip.endingAt(12_000, video = 10_000).end)
        assertEquals(2_000 + Clip.SHORTEST, clip.endingAt(0, video = 10_000).end)
    }

    @Test
    fun aVeryShortVideoStaysWhole() {
        val tiny = Clip(0, 200)
        assertEquals(tiny, tiny.startingAt(150))
        assertEquals(tiny, tiny.endingAt(50, video = 200))
    }

    @Test
    fun turningKeepsTheCut() {
        assertEquals(clip.copy(turns = 1), clip.turned())
        assertEquals(clip, clip.turned().turned().turned().turned())
    }

    @Test
    fun timesShowTenths() {
        assertEquals("0:00.0", preciseTime(0))
        assertEquals("1:04.3", preciseTime(64_390))
        assertEquals("61:00.0", preciseTime(3_660_000))
    }
}
