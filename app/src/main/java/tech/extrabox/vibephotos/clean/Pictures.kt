package tech.extrabox.vibephotos.clean

import java.util.zip.CRC32

private fun big(value: Long, bytes: Int) = ByteArray(bytes) { (value shr (8 * (bytes - 1 - it))).toByte() }

private fun little(value: Long) = big(value, 4).reversedArray()

private fun hex(text: String) = text.chunked(2).map { it.toInt(16).toByte() }.toByteArray()

internal fun cleanJpeg(source: Source): Clean {
    val kept = Kept(source.taken)
    val body = Pieces()
    var at = 2L
    while (true) {
        if (source.byte(at) != 0xFF) throw NotCleanable("Not a sound JPEG")
        while (source.byte(at + 1) == 0xFF) at++
        val kind = source.byte(at + 1)
        if (kind == 0xD9) {
            body.keep(at, at + 2)
            // Behind the picture there can be another one, or the video of a moving photo.
            if (at + 2 < source.size) body.found = true
            break
        }
        val content = at + 4
        val end = at + 2 + source.u16(at + 2)
        fun named(name: String) = end - content > name.length && source.text(content, name.length) == name
        when {
            // How dense the dots are. The small preview that can follow is left out.
            kind == 0xE0 && named("JFIF") ->
                body.add(hex("FFE00010") + source.bytes(content, 12) + byteArrayOf(0, 0))
            kind == 0xE2 && named("ICC_PROFILE") || kind == 0xEE && named("Adobe") -> body.keep(at, end)
            kind in 0xE0..0xEF || kind == 0xFE -> {
                body.found = true
                val block = source.bytes(content, end - content)
                if (named("Exif")) kept.readExif(block)
                if (named("http://ns.adobe.com/xap/1.0/")) kept.readXmp(String(block, Charsets.ISO_8859_1))
            }
            kind == 0xDA -> {
                // The picture itself has no length. It goes on until the next mark that is not part of it.
                var next = end
                while (true) {
                    while (source.byte(next) != 0xFF) next++
                    val mark = source.byte(next + 1)
                    if (mark != 0 && mark != 0xFF && mark !in 0xD0..0xD7) break
                    next += if (mark == 0xFF) 1 else 2
                }
                body.keep(at, next)
                at = next
                continue
            }
            else -> body.keep(at, end)
        }
        at = end
    }
    val exif = kept.exif()?.let { "Exif\u0000\u0000".toByteArray() + it }
    val front = Pieces()
    front.keep(0, 2)
    if (exif != null) front.add(hex("FFE1") + big(exif.size + 2L, 2) + exif)
    return front.then(body)
}

private fun Pieces.then(rest: Pieces): Clean {
    append(rest)
    found = found || rest.found
    return done()
}

internal fun cleanPng(source: Source): Clean {
    val kept = Kept(source.taken)
    val body = Pieces()
    val header = 8 + 12 + source.u32(8)
    var at = header
    while (true) {
        val length = source.u32(at)
        val kind = source.text(at + 4, 4)
        val end = at + 12 + length
        if (end > source.size) throw NotCleanable("Ends too early")
        val isDate = kind == "tIME" || kind == "tEXt" && length > 14 && source.text(at + 8, 14) == "Creation Time\u0000"
        if (kind in PNG_PICTURE || isDate) {
            body.keep(at, end)
        } else {
            body.found = true
            if (kind == "eXIf") kept.readExif(source.bytes(at + 8, length))
            if (kind == "iTXt") kept.readXmp(source.text(at + 8, length.toInt()))
        }
        at = end
        if (kind == "IEND") break
    }
    // Android once left the rest of the original behind the picture after cropping.
    if (at < source.size) body.found = true
    val front = Pieces()
    front.keep(0, header)
    kept.exif()?.let {
        val chunk = "eXIf".toByteArray() + it
        front.add(big(it.size.toLong(), 4) + chunk + big(CRC32().apply { update(chunk) }.value, 4))
    }
    return front.then(body)
}

private val PNG_PICTURE = setOf(
    "PLTE", "IDAT", "IEND", "tRNS", "cHRM", "gAMA", "iCCP", "sRGB", "cICP", "mDCV", "cLLI", "mDCv", "cLLi", "sBIT", "bKGD",
    "pHYs", "acTL", "fcTL", "fdAT",
)

internal fun cleanWebP(source: Source): Clean {
    val kept = Kept(source.taken)
    val body = Pieces()
    var features: ByteArray? = null
    val whole = minOf(8 + source.u32Reversed(4), source.size)
    if (whole < source.size) body.found = true
    var at = 12L
    while (at + 8 <= whole) {
        val length = source.u32Reversed(at + 4)
        val end = at + 8 + length + length % 2
        if (at + 8 + length > whole) throw NotCleanable("Ends too early")
        when (source.text(at, 4)) {
            "VP8X" -> features = source.bytes(at, 18)
            "VP8 ", "VP8L", "ALPH", "ANIM", "ANMF", "ICCP" -> {
                body.keep(at, minOf(end, whole))
                if (end > whole) body.add(byteArrayOf(0))
            }
            "EXIF" -> {
                body.found = true
                kept.readExif(source.bytes(at + 8, length))
            }
            "XMP " -> {
                body.found = true
                kept.readXmp(source.text(at + 8, length.toInt()))
            }
            else -> body.found = true
        }
        at = end
    }
    val exif = kept.exif()
    if (exif != null) {
        body.add("EXIF".toByteArray() + little(exif.size.toLong()) + exif + ByteArray(exif.size % 2))
    }
    features?.let {
        // Says which of the parts are there: here the details, and there is no longer any XMP.
        it[8] = (it[8].toInt() and 0x0C.inv() or if (exif != null) 0x08 else 0).toByte()
    }
    val front = Pieces()
    front.add("RIFF".toByteArray() + little(4L + (features?.size ?: 0) + body.done().size) + "WEBP".toByteArray() + (features ?: ByteArray(0)))
    return front.then(body)
}

internal fun cleanGif(source: Source): Clean {
    val pieces = Pieces()
    fun colours(flags: Int) = if (flags and 0x80 != 0) 3L shl ((flags and 7) + 1) else 0L
    fun afterBlocks(from: Long): Long {
        var at = from
        while (source.byte(at) != 0) at += source.byte(at) + 1
        return at + 1
    }
    var at = 13 + colours(source.byte(10))
    pieces.keep(0, at)
    while (true) {
        when (source.byte(at)) {
            0x3B -> {
                pieces.keep(at, at + 1)
                if (at + 1 < source.size) pieces.found = true
                return pieces.done()
            }
            0x2C -> {
                val end = afterBlocks(at + 10 + colours(source.byte(at + 9)) + 1)
                pieces.keep(at, end)
                at = end
            }
            0x21 -> {
                val end = afterBlocks(at + 2)
                val label = source.byte(at + 1)
                // How long each picture shows, and how often it all repeats.
                val needed = label == 0xF9 ||
                    label == 0xFF && source.byte(at + 2) == 11 && source.text(at + 3, 11) in setOf("NETSCAPE2.0", "ANIMEXTS1.0")
                if (needed) pieces.keep(at, end) else pieces.found = true
                at = end
            }
            else -> throw NotCleanable("Not a sound GIF")
        }
    }
}
