package com.aramith.shadowamp

/**
 * Reads title, artist and length from the start of a music file (MP3, M4A/AAC/ALAC, FLAC),
 * so NAS songs don't have to be downloaded whole. Works on a file cut short after its details.
 */
object TagParser {
    data class Info(val title: String?, val artist: String?, val durationMs: Long)

    fun parse(b: ByteArray, fileSize: Long): Info? = try {
        when {
            b.size >= 8 && ascii(b, 4) == "ftyp" -> parseMp4(b)
            b.size >= 4 && ascii(b, 0) == "fLaC" -> parseFlac(b)
            else -> parseMp3(b, fileSize)
        }
    } catch (e: Exception) {
        null
    }

    private fun ascii(b: ByteArray, off: Int, n: Int = 4) =
        if (off + n <= b.size) String(b, off, n, Charsets.ISO_8859_1) else ""

    private fun u8(b: ByteArray, i: Int) = b[i].toInt() and 0xff
    private fun be32(b: ByteArray, i: Int): Long =
        (u8(b, i).toLong() shl 24) or (u8(b, i + 1).toLong() shl 16) or (u8(b, i + 2).toLong() shl 8) or u8(b, i + 3).toLong()
    private fun be64(b: ByteArray, i: Int): Long = (be32(b, i) shl 32) or be32(b, i + 4)
    private fun le32(b: ByteArray, i: Int): Long =
        u8(b, i).toLong() or (u8(b, i + 1).toLong() shl 8) or (u8(b, i + 2).toLong() shl 16) or (u8(b, i + 3).toLong() shl 24)

    // ---------------- MP4 / M4A ----------------

    private fun parseMp4(b: ByteArray): Info? {
        var title: String? = null
        var artist: String? = null
        var dur = 0L
        val containers = setOf("moov", "udta", "ilst", "trak", "mdia")

        fun walk(start: Int, end: Int) {
            var off = start
            while (off + 8 <= end && off + 8 <= b.size) {
                val prev = off
                var size = be32(b, off)
                val type = ascii(b, off + 4)
                var header = 8
                if (size == 1L && off + 16 <= b.size) { size = be64(b, off + 8); header = 16 }
                if (size == 0L) size = (end - off).toLong()
                if (size < header) return
                val atomEnd = (off + size).coerceAtMost(end.toLong()).toInt()
                when {
                    type == "mvhd" && off + header + 4 <= b.size -> {
                        val p = off + header
                        val v = u8(b, p)
                        if (v == 1 && p + 32 <= b.size) {
                            val ts = be32(b, p + 20); val d = be64(b, p + 24)
                            if (ts > 0) dur = d * 1000 / ts
                        } else if (p + 20 <= b.size) {
                            val ts = be32(b, p + 12); val d = be32(b, p + 16)
                            if (ts > 0) dur = d * 1000 / ts
                        }
                    }
                    type == "meta" -> walk(off + header + 4, atomEnd) // version/flags, then children
                    type in containers -> walk(off + header, atomEnd)
                    type == "©nam" || type == "©ART" -> {
                        val text = mp4Data(b, off + header, atomEnd)
                        if (type == "©nam") title = text else artist = text
                    }
                }
                if (atomEnd <= prev) return
                off = atomEnd
            }
        }
        walk(0, b.size)
        if (dur <= 0 && title == null) return null
        return Info(title, artist, dur)
    }

    private fun mp4Data(b: ByteArray, start: Int, end: Int): String? {
        if (start + 16 > b.size || ascii(b, start + 4) != "data") return null
        val size = be32(b, start).toInt()
        val from = start + 16
        val to = minOf(start + size, end, b.size)
        return if (to > from) String(b, from, to - from, Charsets.UTF_8).trim().ifEmpty { null } else null
    }

    // ---------------- FLAC ----------------

    private fun parseFlac(b: ByteArray): Info? {
        var off = 4
        var title: String? = null
        var artist: String? = null
        var dur = 0L
        while (off + 4 <= b.size) {
            val hdr = u8(b, off)
            val last = hdr and 0x80 != 0
            val type = hdr and 0x7f
            val len = (u8(b, off + 1) shl 16) or (u8(b, off + 2) shl 8) or u8(b, off + 3)
            val p = off + 4
            if (type == 0 && p + 18 <= b.size) {
                val sr = (u8(b, p + 10) shl 12) or (u8(b, p + 11) shl 4) or (u8(b, p + 12) shr 4)
                val total = ((u8(b, p + 13).toLong() and 0x0f) shl 32) or be32(b, p + 14)
                if (sr > 0) dur = total * 1000 / sr
            } else if (type == 4 && p + len <= b.size) {
                var q = p
                val vendor = le32(b, q).toInt(); q += 4 + vendor
                val count = le32(b, q).toInt(); q += 4
                repeat(count) {
                    if (q + 4 > p + len) return@repeat
                    val l = le32(b, q).toInt(); q += 4
                    if (q + l > b.size) return@repeat
                    val kv = String(b, q, l, Charsets.UTF_8); q += l
                    val k = kv.substringBefore('=').uppercase()
                    val v = kv.substringAfter('=', "").trim()
                    if (k == "TITLE" && v.isNotEmpty()) title = v
                    if (k == "ARTIST" && v.isNotEmpty() && artist == null) artist = v
                }
            }
            off = p + len
            if (last) break
        }
        if (dur <= 0 && title == null) return null
        return Info(title, artist, dur)
    }

    // ---------------- MP3 ----------------

    private val BITRATES_V1 = intArrayOf(0, 32, 40, 48, 56, 64, 80, 96, 112, 128, 160, 192, 224, 256, 320, 0)
    private val BITRATES_V2 = intArrayOf(0, 8, 16, 24, 32, 40, 48, 56, 64, 80, 96, 112, 128, 144, 160, 0)
    private val RATES = arrayOf(intArrayOf(44100, 48000, 32000), intArrayOf(22050, 24000, 16000), intArrayOf(11025, 12000, 8000))

    private fun parseMp3(b: ByteArray, fileSize: Long): Info? {
        var title: String? = null
        var artist: String? = null
        var tlen = 0L
        var audioStart = 0
        if (b.size >= 10 && ascii(b, 0, 3) == "ID3") {
            val major = u8(b, 3)
            val flags = u8(b, 5)
            val size = (u8(b, 6) shl 21) or (u8(b, 7) shl 14) or (u8(b, 8) shl 7) or u8(b, 9)
            audioStart = 10 + size + if (flags and 0x10 != 0) 10 else 0
            var off = 10
            if (flags and 0x40 != 0 && major >= 3 && off + 4 <= b.size) {
                // Extended header
                val ext = if (major == 4) (u8(b, off) shl 21) or (u8(b, off + 1) shl 14) or (u8(b, off + 2) shl 7) or u8(b, off + 3)
                else be32(b, off).toInt() + 4
                off += ext
            }
            val end = minOf(10 + size, b.size)
            while (off + (if (major == 2) 6 else 10) <= end) {
                val id: String
                val fsize: Int
                val hdr: Int
                if (major == 2) {
                    id = ascii(b, off, 3)
                    fsize = (u8(b, off + 3) shl 16) or (u8(b, off + 4) shl 8) or u8(b, off + 5)
                    hdr = 6
                } else {
                    id = ascii(b, off, 4)
                    fsize = if (major == 4) (u8(b, off + 4) shl 21) or (u8(b, off + 5) shl 14) or (u8(b, off + 6) shl 7) or u8(b, off + 7)
                    else be32(b, off + 4).toInt()
                    hdr = 10
                }
                if (id.isBlank() || id[0] == '\u0000' || fsize <= 0) break
                val p = off + hdr
                if (p + fsize > b.size) break
                when (id) {
                    "TIT2", "TT2" -> title = id3Text(b, p, fsize)
                    "TPE1", "TP1" -> artist = id3Text(b, p, fsize)
                    "TLEN", "TLE" -> tlen = id3Text(b, p, fsize)?.trim()?.toLongOrNull() ?: 0L
                }
                off = p + fsize
            }
        }
        var dur = tlen
        if (dur <= 0) dur = mp3Duration(b, audioStart, fileSize)
        if (dur <= 0 && title == null) return null
        return Info(title, artist, dur)
    }

    private fun id3Text(b: ByteArray, p: Int, len: Int): String? {
        if (len < 2) return null
        val enc = u8(b, p)
        val data = b.copyOfRange(p + 1, p + len)
        val s = when (enc) {
            1 -> String(data, Charsets.UTF_16)
            2 -> String(data, Charsets.UTF_16BE)
            3 -> String(data, Charsets.UTF_8)
            else -> String(data, Charsets.ISO_8859_1)
        }
        return s.trimEnd('\u0000').substringBefore('\u0000').trim().ifEmpty { null }
    }

    /** Length from the first audio frame: its Xing/Info or VBRI frame count, or the bitrate for constant-bitrate files. */
    private fun mp3Duration(b: ByteArray, start: Int, fileSize: Long): Long {
        var i = start.coerceAtLeast(0)
        val limit = minOf(b.size - 4, i + 65536)
        while (i < limit) {
            if (u8(b, i) == 0xff && (u8(b, i + 1) and 0xe0) == 0xe0) {
                val h1 = u8(b, i + 1); val h2 = u8(b, i + 2); val h3 = u8(b, i + 3)
                val ver = (h1 shr 3) and 3          // 3 = MPEG1, 2 = MPEG2, 0 = MPEG2.5
                val layer = (h1 shr 1) and 3        // 1 = Layer III
                val brIdx = (h2 shr 4) and 0x0f
                val srIdx = (h2 shr 2) and 3
                if (ver != 1 && layer == 1 && brIdx in 1..14 && srIdx < 3) {
                    val v1 = ver == 3
                    val sr = RATES[if (v1) 0 else if (ver == 2) 1 else 2][srIdx]
                    val kbps = if (v1) BITRATES_V1[brIdx] else BITRATES_V2[brIdx]
                    val mono = (h3 shr 6) and 3 == 3
                    val spf = if (v1) 1152 else 576
                    val xingOff = i + 4 + if (v1) (if (mono) 17 else 32) else (if (mono) 9 else 17)
                    val tag = ascii(b, xingOff)
                    if ((tag == "Xing" || tag == "Info") && xingOff + 12 <= b.size) {
                        val flags = be32(b, xingOff + 4)
                        if (flags and 1L != 0L) {
                            val frames = be32(b, xingOff + 8)
                            if (frames > 0) return frames * spf * 1000 / sr
                        }
                    }
                    if (ascii(b, i + 36) == "VBRI" && i + 36 + 18 <= b.size) {
                        val frames = be32(b, i + 36 + 14)
                        if (frames > 0) return frames * spf * 1000 / sr
                    }
                    val audioBytes = fileSize - i
                    return if (kbps > 0 && audioBytes > 0) audioBytes * 8 / kbps else 0L
                }
            }
            i++
        }
        return 0L
    }
}
