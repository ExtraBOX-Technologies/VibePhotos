package tech.extrabox.vibephotos.clean

/** WebM and MKV videos. Like MP4, they point into themselves, so what has to go is blanked out in place. */
internal fun cleanMatroska(source: Source) = Matroska(source).clean()

private class Matroska(private val source: Source) {
    private class Element(val id: Long, val at: Long, val body: Long, val end: Long)

    private val patches = Patches(source)

    fun clean(): Clean {
        val segment = elements(0, source.size).find { it.id == SEGMENT } ?: throw NotCleanable("No video in it")
        if (segment.end < source.size) patches.found = true
        for (part in elements(segment.body, segment.end)) {
            when (part.id) {
                INFO -> elements(part.body, part.end).forEach {
                    // These two have to be there, but nothing says that they have to say anything.
                    if (it.id == WRITER || it.id == PROGRAM) blank(it) else if (it.id !in PLAYING) remove(it)
                }
                TRACKS -> elements(part.body, part.end).filter { it.id == TRACK }.forEach(::track)
                INDEX -> elements(part.body, part.end).filter { it.id == INDEX_ENTRY && pointsToDetails(it) }.forEach(::remove)
                TAGS, ATTACHMENTS, CHAPTERS -> remove(part)
                CHECKSUM -> remove(part)
            }
        }
        return patches.done(segment.end)
    }

    private fun track(track: Element) {
        for (part in elements(track.body, track.end)) {
            if (part.id == TRACK_KIND && source.number(part.body, (part.end - part.body).toInt()) !in SHOWN) {
                throw NotCleanable("Details spread through the video")
            }
            if (part.id == NAME || part.id == CHECKSUM) remove(part)
        }
    }

    private fun pointsToDetails(entry: Element) = elements(entry.body, entry.end)
        .any { it.id == POINTS_TO && source.number(it.body, (it.end - it.body).toInt()) in setOf(TAGS, ATTACHMENTS, CHAPTERS) }

    private fun elements(from: Long, to: Long): List<Element> {
        val found = ArrayList<Element>()
        var at = from
        while (at < to) {
            val idLength = Integer.numberOfLeadingZeros(source.byte(at)) - 23
            if (idLength > 4) throw NotCleanable("Not a sound file")
            val id = source.number(at, idLength)
            val sizeLength = Integer.numberOfLeadingZeros(source.byte(at + idLength)) - 23
            if (sizeLength > 8) throw NotCleanable("Not a sound file")
            val body = at + idLength + sizeLength
            val open = (1L shl 7 * sizeLength) - 1
            val size = source.number(at + idLength, sizeLength) and open
            // Recorded live, it may not say where it ends.
            if (size == open && id != SEGMENT) throw NotCleanable("Of unknown length")
            val end = if (size == open) to else body + size
            if (end > to) throw NotCleanable("Ends too early")
            found += Element(id, at, body, end)
            at = end
        }
        return found
    }

    private fun blank(element: Element) {
        if (!source.isBlank(element.body, element.end)) patches.found = true
        patches.blank(element.body, element.end)
    }

    /** Turns it into the kind of element that means nothing, of the same length. */
    private fun remove(element: Element) {
        if (element.id != CHECKSUM && element.id != NOTHING) patches.found = true
        val sizeLength = (element.body - element.at - 1).toInt().coerceAtMost(8)
        val content = element.end - element.at - 1 - sizeLength
        val size = content or (1L shl 7 * sizeLength)
        patches.write(element.at, ByteArray(1 + sizeLength) { if (it == 0) NOTHING.toByte() else (size shr 8 * (sizeLength - it)).toByte() })
        patches.blank(element.at + 1 + sizeLength, element.end)
    }

    private companion object {
        const val SEGMENT = 0x18538067L
        const val INFO = 0x1549A966L
        const val TRACKS = 0x1654AE6BL
        const val TRACK = 0xAEL
        const val TRACK_KIND = 0x83L
        const val NAME = 0x536EL
        const val INDEX = 0x114D9B74L
        const val INDEX_ENTRY = 0x4DBBL
        const val POINTS_TO = 0x53ABL
        const val TAGS = 0x1254C367L
        const val ATTACHMENTS = 0x1941A469L
        const val CHAPTERS = 0x1043A770L
        const val WRITER = 0x4D80L
        const val PROGRAM = 0x5741L
        const val CHECKSUM = 0xBFL
        const val NOTHING = 0xECL

        /** The length of a second, the length of the video, and when it was recorded. */
        val PLAYING = setOf(0x2AD7B1L, 0x4489L, 0x4461L)

        /** Video, sound and subtitles. */
        val SHOWN = setOf(1L, 2L, 17L)
    }
}
