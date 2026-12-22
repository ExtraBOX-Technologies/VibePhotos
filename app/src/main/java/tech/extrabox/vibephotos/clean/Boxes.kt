package tech.extrabox.vibephotos.clean

/**
 * MP4, MOV and 3GP videos and HEIC and AVIF photos are all built of boxes in boxes. Some boxes hold
 * the positions of others in the file, so what has to go is blanked out where it is.
 */
internal fun cleanBoxes(source: Source) = Boxes(source).clean()

/** What to write where to turn it, or null if it does not say which way is up. */
internal fun turnedBoxes(source: Source, turns: Int) = Boxes(source).turned(turns)

private class Box(val type: String, val at: Long, val body: Long, val end: Long)

private class Boxes(private val source: Source) {
    private val patches = Patches(source)

    fun clean(): Clean {
        val all = boxes(0, source.size, outermost = true)
        if (all.none { it.type == "moov" || isPicture(it) }) throw NotCleanable("No picture or video in it")
        val kept = all.filter { it.type in OUTER || isPicture(it) }
        val fragments = kept.any { it.type == "moof" }
        for (box in all) {
            when {
                box !in kept -> remove(box)
                box.type == "moov" -> movie(box, fragments)
                box.type == "meta" -> picture(box)
            }
        }
        // What comes last can go altogether, as nothing after it would move.
        val end = kept.last().end
        if (source.size > end && !source.isBlank(end, minOf(source.size, end + 4096))) patches.found = true
        return patches.done(end)
    }

    fun turned(turns: Int): List<Pair<Long, ByteArray>>? {
        val all = boxes(0, source.size, outermost = true)
        all.find(::isPicture)?.let { return turnedPicture(it, turns) }
        val movie = all.find { it.type == "moov" } ?: return null
        val shown = boxes(movie.body, movie.end).filter { it.type == "trak" }.map { boxes(it.body, it.end) }.filter { track ->
            track.find { it.type == "mdia" }?.let { handler(boxes(it.body, it.end)) } in setOf("vide", "auxv")
        }
        if (shown.isEmpty()) return null
        return shown.map { track -> turnedTrack(track.find { it.type == "tkhd" } ?: return null, turns) ?: return null }
    }

    /** Photos say it in steps, counted the other way round. */
    private fun turnedPicture(meta: Box, turns: Int): List<Pair<Long, ByteArray>>? {
        val properties = boxes(meta.body + 4, meta.end).filter { it.type == "iprp" }.flatMap { boxes(it.body, it.end) }
            .filter { it.type == "ipco" }.flatMap { boxes(it.body, it.end) }
        val step = properties.singleOrNull { it.type == "irot" } ?: return null
        if (properties.any { it.type == "imir" }) return null
        val now = source.byte(step.body) and 3
        // Some cameras also say it in the details. Others leave it at 1 there, whatever it is.
        val again = try {
            val parts = boxes(meta.body + 4, meta.end)
            val id = parts.find { it.type == "iinf" }?.let(::items)?.entries?.singleOrNull { it.value.type == "Exif" }?.key
            val places = parts.find { it.type == "iloc" }?.let { places(it, parts.find { part -> part.type == "idat" }) }
            places?.get(id)?.singleOrNull()?.let { (at, _) ->
                turnedExif(source, at + 4 + source.u32(at), turns, right = listOf(1, 8, 3, 6)[now])
            }
        } catch (_: NotCleanable) {
            null
        }
        return listOfNotNull(step.body to byteArrayOf((now - turns and 3).toByte()), again)
    }

    /** Videos say it with a matrix: where each point of the picture goes on the screen. */
    private fun turnedTrack(header: Box, turns: Int): Pair<Long, ByteArray>? {
        val at = header.body + if (source.byte(header.body) == 1) 52 else 40
        fun fixed(index: Int) = source.u32(at + 4 * index).toInt()
        var (a, b) = fixed(0) to fixed(1)
        var (c, d) = fixed(3) to fixed(4)
        val whole = listOf(a, b, c, d)
        if (whole.any { it != 0 && it != ONE && it != -ONE } || whole.count { it != 0 } != 2) return null
        repeat(turns) {
            val (oldA, oldC) = a to c
            a = -b
            b = oldA
            c = -d
            d = oldC
        }
        // Moved so that it still starts at the top left.
        val (width, height) = fixed(9) to fixed(10)
        fun start(byWidth: Int, byHeight: Int): Int {
            val right = Integer.signum(byWidth) * width
            val below = Integer.signum(byHeight) * height
            return -minOf(0, right, below, right + below)
        }
        val matrix = listOf(a, b, 0, c, d, 0, start(a, c), start(b, d), fixed(8))
        return at to matrix.map(::size).reduce(ByteArray::plus)
    }

    private fun boxes(from: Long, to: Long, outermost: Boolean = false): List<Box> {
        val found = ArrayList<Box>()
        var at = from
        while (to - at >= 8) {
            var size = source.u32(at)
            var header = 8L
            if (size == 1L && to - at >= 16) {
                size = source.number(at + 8, 8)
                header = 16
            } else if (size == 0L) {
                // The last one may leave it open. Inside others, this is how old files end a list.
                if (!outermost) break
                size = to - at
            }
            if (size < header || size > to - at) {
                // Some phones put things of their own behind a complete file.
                if (outermost && found.any { it.type == "mdat" } && found.any { it.type == "moov" || it.type == "meta" }) break
                throw NotCleanable("Not a sound file")
            }
            found += Box(source.text(at + 4, 4), at, at + header, at + size)
            at += size
        }
        return found
    }

    private fun remove(box: Box) {
        if (box.type !in EMPTY) patches.found = true
        patches.write(box.at + 4, "free".toByteArray())
        patches.blank(box.body, box.end)
    }

    private fun handler(from: List<Box>) = from.find { it.type == "hdlr" }?.let { source.text(it.body + 8, 4) }

    private fun isPicture(box: Box) = box.type == "meta" && box.end - box.body > 12 &&
        source.text(box.body + 8, 4) == "hdlr" && handler(boxes(box.body + 4, box.end)) == "pict"

    // region Videos

    private fun movie(movie: Box, fragments: Boolean) {
        val parts = boxes(movie.body, movie.end)
        if (parts.any { it.type == "cmov" }) throw NotCleanable("Packed")
        val tracks = parts.filter { it.type == "trak" }
        val (kept, others) = tracks.partition { track ->
            boxes(track.body, track.end).find { it.type == "mdia" }?.let { handler(boxes(it.body, it.end)) } in SHOWN
        }
        // Tracks of positions, movements and so on, with what they hold.
        others.forEach { track ->
            if (fragments) throw NotCleanable("Details spread through the video")
            samples(track)
            remove(track)
        }
        kept.forEach { track(it, alone = others.isEmpty()) }
        for (part in parts) {
            when (part.type) {
                "mvhd", "trak", "mvex", "iods" -> Unit
                "meta" -> if (!keepDate(part)) remove(part)
                else -> remove(part)
            }
        }
    }

    private fun track(track: Box, alone: Boolean) {
        for (part in boxes(track.body, track.end)) {
            when {
                part.type == "mdia" -> media(part)
                part.type == "tref" && alone -> Unit
                part.type !in TRACK -> remove(part)
            }
        }
    }

    private fun media(media: Box) {
        val parts = boxes(media.body, media.end)
        val isSound = handler(parts) == "soun"
        for (part in parts) {
            when (part.type) {
                "mdhd", "elng" -> Unit
                "hdlr" -> unname(part)
                "minf" -> boxes(part.body, part.end).forEach {
                    if (it.type == "hdlr") unname(it)
                    if (it.type == "udta" || it.type == "meta" || it.type == "uuid") remove(it)
                    if (it.type == "stbl") {
                        boxes(it.body, it.end).find { table -> table.type == "stsd" }?.let { table -> description(table, isSound) }
                    }
                }
                else -> remove(part)
            }
        }
    }

    /** Programs like to leave their name here. */
    private fun unname(handler: Box) {
        val name = handler.body + 24
        if (name < handler.end && !source.isBlank(name, handler.end)) patches.found = true
        patches.blank(name, handler.end)
    }

    /** The maker and the name of the encoder. */
    private fun description(table: Box, isSound: Boolean) {
        for (entry in boxes(table.body + 8, table.end)) {
            val notes = if (isSound) listOf(20 to 24) else listOf(20 to 24, 50 to 82)
            for ((from, to) in notes) {
                if (entry.at + to > entry.end) continue
                if (!source.isBlank(entry.at + from, entry.at + to)) patches.found = true
                patches.blank(entry.at + from, entry.at + to)
            }
        }
    }

    /** Blanks out everything a track holds. */
    private fun samples(track: Box) {
        val tables = boxes(track.body, track.end).filter { it.type == "mdia" }.flatMap { boxes(it.body, it.end) }
            .filter { it.type == "minf" }.flatMap { boxes(it.body, it.end) }
            .filter { it.type == "stbl" }.flatMap { boxes(it.body, it.end) }.associateBy { it.type }
        val sizes = tables["stsz"] ?: throw NotCleanable("Cannot find all details")
        val groups = tables["stsc"] ?: throw NotCleanable("Cannot find all details")
        val (places, wide) = tables["stco"]?.let { it to 4 } ?: tables["co64"]?.let { it to 8 }
            ?: throw NotCleanable("Cannot find all details")
        val same = source.u32(sizes.body + 4)
        val count = source.u32(sizes.body + 8)
        val groupCount = source.u32(groups.body + 4)
        val chunks = source.u32(places.body + 4)
        var sample = 0L
        var group = 0L
        for (chunk in 0 until chunks) {
            while (group + 1 < groupCount && source.u32(groups.body + 8 + 12 * (group + 1)) <= chunk + 1) group++
            val inChunk = source.u32(groups.body + 8 + 12 * group + 4)
            val from = source.number(places.body + 8 + wide * chunk, wide)
            var length = 0L
            repeat(inChunk.toInt()) {
                if (sample < count) length += if (same > 0) same else source.u32(sizes.body + 12 + 4 * sample)
                sample++
            }
            patches.blank(from, from + length)
        }
        if (sample < count) throw NotCleanable("Cannot find all details")
    }

    /**
     * iPhones note here when a video was taken, with the time zone, and go by it. The box is written
     * anew with only that in it. False if it has no such date.
     */
    private fun keepDate(meta: Box): Boolean {
        val from = if (meta.end - meta.body > 12 && source.text(meta.body + 4, 4) == "hdlr") meta.body else meta.body + 4
        val parts = boxes(from, meta.end)
        val keys = parts.find { it.type == "keys" } ?: return false
        val values = parts.find { it.type == "ilst" } ?: return false
        val index = boxes(keys.body + 8, keys.end).indexOfFirst {
            source.text(it.body, (it.end - it.body).toInt().coerceAtMost(200)) == CREATED
        }
        val value = boxes(values.body, values.end).find { source.u32(it.at + 4) == index + 1L } ?: return false
        val data = boxes(value.body, value.end).find { it.type == "data" && it.end - it.body in 9..60 } ?: return false
        val date = source.text(data.body + 8, (data.end - data.body - 8).toInt())
        if (!date.all("0123456789:+-.TZ"::contains)) return false

        val handler = box("hdlr", ByteArray(8) + "mdta".toByteArray() + ByteArray(13))
        val key = box("keys", ByteArray(4) + size(1) + box("mdta", CREATED.toByteArray()))
        val list = box("ilst", box(String(size(1), Charsets.ISO_8859_1), box("data", size(1) + ByteArray(4) + date.toByteArray())))
        val fresh = handler + key + list
        val left = meta.end - from - fresh.size
        if (left != 0L && left < 8) return false
        patches.write(from, fresh)
        if (left > 0) {
            patches.write(from + fresh.size, size(left.toInt()) + "free".toByteArray())
            patches.blank(from + fresh.size + 8, meta.end)
        }
        patches.found = true
        return true
    }

    private fun size(value: Int) = ByteArray(4) { (value shr (8 * (3 - it))).toByte() }

    private fun box(type: String, content: ByteArray) = size(content.size + 8) + type.toByteArray(Charsets.ISO_8859_1) + content

    // endregion
    // region Photos

    private fun picture(meta: Box) {
        val parts = boxes(meta.body + 4, meta.end)
        val items = parts.find { it.type == "iinf" }?.let(::items) ?: throw NotCleanable("No list of contents")
        val references = parts.find { it.type == "iref" }?.let { boxes(it.body + 4, it.end) }.orEmpty()
        val wideIds = parts.find { it.type == "iref" }?.let { source.byte(it.body) == 1 } ?: false
        val previews = references.filter { it.type == "thmb" }.onEach {
            // No longer the preview of anything.
            patches.write(it.at + 4, "free".toByteArray())
            patches.found = true
        }.map { source.number(it.body, if (wideIds) 4 else 2) }.toSet()

        val places = parts.find { it.type == "iloc" }?.let { places(it, parts.find { part -> part.type == "idat" }) }
            ?: throw NotCleanable("No list of places")
        for ((id, item) in items) {
            val isPreview = id in previews
            if (item.type in PICTURES && !isPreview) continue
            // Marked as not meant to be shown by itself.
            if (isPreview) patches.write(item.at + 11, byteArrayOf((source.byte(item.at + 11) or 1).toByte()))
            val stretches = places[id] ?: throw NotCleanable("Cannot find all details")
            patches.found = true
            val only = stretches.singleOrNull()
            val fresh = if (item.type == "Exif" && only != null) {
                val kept = Kept(source.taken).apply { readExifItem(source.bytes(only.first, only.second)) }
                // Android insists on the name, which the number in front says to skip.
                kept.exif(only.second - 10)?.let { size(6) + "Exif\u0000\u0000".toByteArray() + it }
            } else {
                null
            }
            if (fresh != null && only != null && fresh.size <= only.second) {
                patches.write(only.first, fresh)
                patches.blank(only.first + fresh.size, only.first + only.second)
            } else {
                stretches.forEach { (from, length) -> patches.blank(from, from + length) }
            }
        }
        for (part in parts) {
            when (part.type) {
                "hdlr" -> unname(part)
                "iprp" -> boxes(part.body, part.end).filter { it.type == "ipco" }
                    .flatMap { boxes(it.body, it.end) }.filter { it.type in NOTES }.forEach(::remove)
                "pitm", "iloc", "iinf", "iref", "idat", "grpl", "dinf" -> Unit
                else -> remove(part)
            }
        }
    }

    /** Starts with how far away the block itself is. */
    private fun Kept.readExifItem(item: ByteArray) {
        if (item.size < 12) return
        val skip = item.take(4).fold(0) { sum, byte -> sum shl 8 or (byte.toInt() and 0xFF) }
        if (skip in 0..item.size - 12) readExif(item.copyOfRange(4 + skip, item.size))
    }

    private class Item(val type: String, val at: Long)

    private fun items(list: Box): Map<Long, Item> {
        val first = list.body + if (source.byte(list.body) == 0) 6 else 8
        return boxes(first, list.end).filter { it.type == "infe" }.associate {
            val id = when (source.byte(it.body)) {
                2 -> 2
                3 -> 4
                else -> throw NotCleanable("Old list of contents")
            }
            source.number(it.body + 4, id) to Item(source.text(it.body + 4 + id + 2, 4), it.at)
        }
    }

    /** Where in the file each item is, as starts and lengths. */
    private fun places(list: Box, inside: Box?): Map<Long, List<Pair<Long, Long>>> {
        val version = source.byte(list.body)
        val sizes = source.u16(list.body + 4)
        val startSize = sizes shr 12
        val lengthSize = sizes shr 8 and 15
        val baseSize = sizes shr 4 and 15
        val indexSize = if (version > 0) sizes and 15 else 0
        val idSize = if (version < 2) 2 else 4
        var at = list.body + 6
        fun next(bytes: Int) = source.number(at, bytes).also { at += bytes }
        return (0 until next(idSize)).associate {
            val id = next(idSize)
            val method = if (version > 0) next(2).toInt() and 15 else 0
            next(2)
            val base = next(baseSize)
            val start = when {
                method == 0 -> 0L
                method == 1 && inside != null -> inside.body
                else -> -1L
            }
            id to List(next(2).toInt()) {
                next(indexSize)
                val from = start + base + next(startSize)
                val length = next(lengthSize)
                if (start < 0 || length == 0L) -1L to 0L else from to length
            }.also { stretches ->
                // Only a problem for what has to go, and that is looked up in here.
                if (stretches.any { it.first < 0 }) unknown += id
            }
        }.filterKeys { it !in unknown }
    }

    private val unknown = HashSet<Long>()

    // endregion

    private companion object {
        val OUTER = setOf("ftyp", "styp", "moov", "mdat", "moof", "sidx", "ssix", "mfra", "wide")
        val EMPTY = setOf("free", "skip")
        val TRACK = setOf("tkhd", "edts", "tapt")
        val SHOWN = setOf("vide", "soun", "auxv", "pict")
        val PICTURES = setOf("hvc1", "hev1", "lhv1", "av01", "avc1", "jpeg", "grid", "iden", "iovl", "tmap", "tili", "unci")

        /** Descriptions among the properties of a picture. When it was taken stays. */
        val NOTES = setOf("udes", "uuid", "cdsc", "udta")
        const val CREATED = "com.apple.quicktime.creationdate"
        const val ONE = 0x10000
    }
}
