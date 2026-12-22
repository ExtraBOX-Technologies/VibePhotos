package tech.extrabox.vibephotos.data

import java.time.LocalDate
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Test
import tech.extrabox.vibephotos.ui.GridRow
import tech.extrabox.vibephotos.ui.gridRows
import tech.extrabox.vibephotos.ui.trashRows

class SourcesTest {
    private val today = LocalDate.of(2026, 12, 22)

    private fun item(
        id: Long,
        date: String,
        video: Boolean = false,
        name: String = "IMG_$id.jpg",
        folder: String = "Camera",
        path: String = "DCIM/$folder/",
        favorite: Boolean = false,
    ) = MediaItem(
        id = id,
        isVideo = video,
        name = name,
        mimeType = if (video) "video/mp4" else "image/jpeg",
        time = LocalDate.parse(date).atTime(12, 0).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli(),
        version = 0,
        size = 1,
        width = 1,
        height = 1,
        durationMs = 0,
        folderId = folder.hashCode().toLong(),
        folder = folder,
        path = path,
        isFavorite = favorite,
    )

    private val items = listOf(
        item(1, "2024-03-02", video = true),
        item(2, "2025-03-09"),
        item(3, "2025-03-09", video = true),
        item(4, "2025-12-22", favorite = true),
        item(5, "2026-12-21", folder = "Screenshots", path = "Pictures/Screenshots/"),
        item(6, "2026-12-22", name = "lighthouse.jpg"),
    )
    private val albums = listOf(Album(9, "Cape Town", setOf(2, 6)))

    private fun found(query: String) = search(query, items, albums, today).map { it.id }

    @Test
    fun everyWordNarrowsTheSearch() {
        assertEquals(listOf(1L, 2L, 3L), found("march"))
        assertEquals(listOf(2L, 3L), found("March 2025"))
        assertEquals(listOf(3L), found("videos march 2025"))
        assertEquals(emptyList<Long>(), found("videos december"))
        assertEquals(emptyList<Long>(), found("  "))
    }

    @Test
    fun namesAlbumsAndKindsAreFound() {
        assertEquals(listOf(6L), found("LightHouse"))
        assertEquals(listOf(2L, 6L), found("cape town"))
        assertEquals(listOf(5L), found("screenshots"))
        assertEquals(listOf(4L), found("favourites"))
        assertEquals(listOf(6L), found("today"))
        assertEquals(listOf(5L), found("yesterday"))
    }

    @Test
    fun onThisDayLooksAtEarlierYearsOnly() {
        val memories = Source.OnThisDay.items(Library(items), albums, today)
        assertEquals(listOf(4L), memories.map { it.id })
    }

    @Test
    fun datesAreReadFromFileNames() {
        val now = today.atStartOfDay(ZoneId.systemDefault()).toInstant()
        fun read(name: String) = timeInName(name, now)?.let {
            java.time.Instant.ofEpochMilli(it).atZone(ZoneId.systemDefault()).toLocalDateTime().toString()
        }
        assertEquals("2024-05-12T09:08:07", read("IMG_20240512_090807.jpg"))
        assertEquals("2024-05-12T09:08:07", read("PXL_20240512_090807123.jpg"))
        assertEquals("2024-05-12T09:08:07", read("Screenshot_20240512-090807.png"))
        assertEquals("2024-05-12T12:00", read("IMG-20240512-WA0003.jpg"))
        assertEquals("2024-05-12T09:08:07", read("signal-2024-05-12-09-08-07-123.jpg"))
        assertEquals("2024-05-12T09:08:07", read("Photo 2024-05-12 at 09.08.07.jpeg"))
        // Long numbers, impossible dates and the future are not dates.
        listOf("1720240512090807.jpg", "20240231.jpg", "IMG_20310101.jpg", "DSC_0042.jpg")
            .forEach { assertEquals(it, null, read(it)) }
    }

    @Test
    fun headingsFollowDaysAndThenMonths() {
        fun titles(columns: Int) = gridRows(items, columns, today)
            .filterIsInstance<GridRow.Heading>().map { it.title }
        assertEquals(
            listOf("2 March 2024", "9 March 2025", "22 December 2025", "Yesterday", "Today"),
            titles(columns = 4),
        )
        assertEquals(
            listOf("March 2024", "March 2025", "December 2025", "December 2026"),
            titles(columns = 6),
        )
        val keys = gridRows(items, 4, today).map { it.key }
        assertEquals(keys.size, keys.toSet().size)
    }

    @Test
    fun deletedPhotosAreGroupedByWhenTheyGo() {
        fun gone(id: Long, taken: String, days: Long) = item(id, taken).copy(
            expires = today.plusDays(days).atTime(12, 0).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli(),
        )
        // Taken on the same day but deleted on different ones, with others in between.
        val rows = trashRows(
            listOf(
                gone(1, "2026-12-22", 30),
                gone(2, "2025-07-04", 30),
                gone(3, "2026-12-22", 30),
                gone(4, "2025-07-04", 1),
                gone(5, "2026-12-22", 0),
            ),
            today,
        )
        assertEquals(listOf("30 days left", "1 day left", "Last day"), rows.filterIsInstance<GridRow.Heading>().map { it.title })
        assertEquals(listOf(1L, 2L, 3L, 4L, 5L), rows.filterIsInstance<GridRow.Photo>().map { it.item.id })
        assertEquals(rows.size, rows.map { it.key }.toSet().size)
    }
}
