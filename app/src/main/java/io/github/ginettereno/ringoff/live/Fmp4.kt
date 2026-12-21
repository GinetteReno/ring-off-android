package io.github.ginettereno.ringoff.live

/**
 * Just enough of fragmented MP4 to check go2rtc's init segment and keep its
 * fragment times running forward. Reads are bounds-checked; anything that does
 * not parse is left alone.
 */
internal object Fmp4 {
    class Box(val type: String, val start: Int, private val header: Int, val end: Int) {
        val body: Int get() = start + header
    }

    /** The boxes from [from] to [to], or null when they don't fit exactly. */
    fun boxes(data: ByteArray, from: Int, to: Int): List<Box>? {
        val list = mutableListOf<Box>()
        var p = from
        while (p < to) {
            if (p + 8 > to) return null
            var size = u32(data, p)
            var header = 8
            if (size == 1L) {
                if (p + 16 > to) return null
                size = u64(data, p + 8)
                header = 16
            } else if (size == 0L) {
                size = (to - p).toLong()
            }
            if (size < header || size > to - p) return null
            list += Box(String(data, p + 4, 4, Charsets.ISO_8859_1), p, header, p + size.toInt())
            p += size.toInt()
        }
        return list
    }

    /** go2rtc's init segment is ftyp then moov. */
    fun isInitSegment(data: ByteArray): Boolean {
        val top = boxes(data, 0, data.size) ?: return false
        return top.firstOrNull()?.type == "ftyp" && top.any { it.type == "moov" }
    }

    /** Each track's timescale by track id, from the init segment. */
    fun timescales(init: ByteArray): Map<Long, Long> {
        val result = mutableMapOf<Long, Long>()
        val moov = boxes(init, 0, init.size)?.firstOrNull { it.type == "moov" } ?: return result
        for (trak in boxes(init, moov.body, moov.end).orEmpty().filter { it.type == "trak" }) {
            val parts = boxes(init, trak.body, trak.end) ?: continue
            val tkhd = parts.firstOrNull { it.type == "tkhd" } ?: continue
            val mdhd = parts.firstOrNull { it.type == "mdia" }
                ?.let { boxes(init, it.body, it.end) }?.firstOrNull { it.type == "mdhd" } ?: continue
            val id = field(init, tkhd, if (init[tkhd.body].toInt() == 1) 20 else 12) ?: continue
            val timescale = field(init, mdhd, if (init[mdhd.body].toInt() == 1) 20 else 12) ?: continue
            if (timescale > 0) result[id] = timescale
        }
        return result
    }

    /** The 32-bit field [offset] bytes into [box]'s body, if the box holds it. */
    fun field(data: ByteArray, box: Box, offset: Int): Long? =
        if (box.body + offset + 4 <= box.end) u32(data, box.body + offset) else null

    fun u32(data: ByteArray, at: Int): Long =
        (data[at].toLong() and 0xff shl 24) or (data[at + 1].toLong() and 0xff shl 16) or
            (data[at + 2].toLong() and 0xff shl 8) or (data[at + 3].toLong() and 0xff)

    fun u64(data: ByteArray, at: Int): Long = (u32(data, at) shl 32) or u32(data, at + 4)

    fun put32(data: ByteArray, at: Int, value: Long) {
        for (i in 0..3) data[at + i] = (value shr (24 - 8 * i)).toByte()
    }
}

/**
 * go2rtc's fragment times start at zero and grow. When a track's time jumps back,
 * as when the stream's clock starts over, this shifts that track's fragments to
 * carry on from where it was, so the player keeps going instead of waiting for a
 * time it has already passed. It rewrites the tfdt box in place.
 */
internal class FragmentClock(private val timescales: Map<Long, Long>) {
    private val shift = mutableMapOf<Long, Long>()
    private val next = mutableMapOf<Long, Long>()

    /** Returns true when a track's clock had started over. */
    fun adjust(fragment: ByteArray): Boolean {
        var restarted = false
        val top = Fmp4.boxes(fragment, 0, fragment.size) ?: return false
        for (moof in top.filter { it.type == "moof" }) {
            for (traf in Fmp4.boxes(fragment, moof.body, moof.end).orEmpty().filter { it.type == "traf" }) {
                val parts = Fmp4.boxes(fragment, traf.body, traf.end) ?: continue
                val tfhd = parts.firstOrNull { it.type == "tfhd" } ?: continue
                val tfdt = parts.firstOrNull { it.type == "tfdt" } ?: continue
                val track = Fmp4.field(fragment, tfhd, 4) ?: continue
                val timescale = timescales[track] ?: continue
                val wide = fragment[tfdt.body].toInt() == 1
                if (tfdt.body + (if (wide) 12 else 8) > tfdt.end) continue
                val raw = if (wide) Fmp4.u64(fragment, tfdt.body + 4) else Fmp4.u32(fragment, tfdt.body + 4)
                var offset = shift[track] ?: 0
                val expected = next[track]
                if (expected != null && raw + offset < expected - timescale) {
                    offset = expected - raw
                    shift[track] = offset
                    restarted = true
                }
                val time = raw + offset
                if (offset != 0L) {
                    if (wide) {
                        Fmp4.put32(fragment, tfdt.body + 4, time ushr 32)
                        Fmp4.put32(fragment, tfdt.body + 8, time)
                    } else if (time <= 0xffffffffL) {
                        Fmp4.put32(fragment, tfdt.body + 4, time)
                    }
                }
                next[track] = time + duration(fragment, tfhd, parts.firstOrNull { it.type == "trun" })
            }
        }
        return restarted
    }

    /** The fragment's length in the track's timescale, from trun or tfhd's default. */
    private fun duration(data: ByteArray, tfhd: Fmp4.Box, trun: Fmp4.Box?): Long {
        if (trun == null) return 0
        val tfhdFlags = (Fmp4.field(data, tfhd, 0) ?: return 0) and 0xffffff
        var p = 8
        if (tfhdFlags and 0x1 != 0L) p += 8
        if (tfhdFlags and 0x2 != 0L) p += 4
        val defaultDuration = if (tfhdFlags and 0x8 != 0L) Fmp4.field(data, tfhd, p) ?: 0 else 0
        val flags = (Fmp4.field(data, trun, 0) ?: return 0) and 0xffffff
        val count = Fmp4.field(data, trun, 4) ?: return 0
        if (flags and 0x100 == 0L) return defaultDuration * count
        var q = 8
        if (flags and 0x1 != 0L) q += 4
        if (flags and 0x4 != 0L) q += 4
        val stride = 4 * listOf(0x100, 0x200, 0x400, 0x800).count { flags and it.toLong() != 0L }
        var total = 0L
        for (i in 0 until count.coerceAtMost(10_000)) {
            total += Fmp4.field(data, trun, q) ?: break
            q += stride
        }
        return total
    }
}
