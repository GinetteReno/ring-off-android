package io.github.ginettereno.ringoff.live

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream

class FragmentClockTest {
    private fun box(type: String, body: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(int(8 + body.size))
        out.write(type.toByteArray(Charsets.ISO_8859_1))
        out.write(body)
        return out.toByteArray()
    }

    private fun int(value: Int) = byteArrayOf((value shr 24).toByte(), (value shr 16).toByte(), (value shr 8).toByte(), value.toByte())

    /** go2rtc's layout: moof > mfhd, traf > tfhd (default duration), tfdt, trun; then mdat. */
    private fun fragment(track: Int, time: Int, duration: Int): ByteArray {
        val tfhd = box("tfhd", int(0x000008) + int(track) + int(duration))
        val tfdt = box("tfdt", int(0) + int(time))
        val trun = box("trun", int(0x000201) + int(1) + int(0) + int(4))
        val moof = box("moof", box("mfhd", int(0) + int(1)) + box("traf", tfhd + tfdt + trun))
        return moof + box("mdat", int(0))
    }

    private fun init(vararg tracks: Pair<Int, Int>): ByteArray {
        val traks = tracks.map { (id, timescale) ->
            box("trak", box("tkhd", int(0) + int(0) + int(0) + int(id)) + box("mdia", box("mdhd", int(0) + int(0) + int(0) + int(timescale))))
        }.reduce(ByteArray::plus)
        return box("ftyp", "isom".toByteArray()) + box("moov", traks)
    }

    private fun time(fragment: ByteArray): Long {
        val at = (0..fragment.size - 4).first { String(fragment, it, 4, Charsets.ISO_8859_1) == "tfdt" } + 8
        return Fmp4.u32(fragment, at)
    }

    @Test
    fun readsTheInitSegment() {
        val init = init(1 to 90_000, 2 to 48_000)
        assertTrue(Fmp4.isInitSegment(init))
        assertEquals(mapOf(1L to 90_000L, 2L to 48_000L), Fmp4.timescales(init))
        assertFalse(Fmp4.isInitSegment("this is not an mp4 init segment".toByteArray()))
        assertFalse(Fmp4.isInitSegment(fragment(1, 0, 3600)))
    }

    @Test
    fun carriesOnWhenTheStreamsClockStartsOver() {
        val clock = FragmentClock(Fmp4.timescales(init(1 to 90_000, 2 to 48_000)))
        var video = 0
        repeat(100) {
            val next = fragment(1, video, 3600)
            assertFalse(clock.adjust(next))
            assertEquals(video.toLong(), time(next))
            video += 3600
        }
        val audio = fragment(2, 0, 1024)
        assertFalse(clock.adjust(audio))
        // The clock starts over: the fragments continue from 360000.
        val restarted = fragment(1, 0, 3600)
        assertTrue(clock.adjust(restarted))
        assertEquals(360_000L, time(restarted))
        val after = fragment(1, 3600, 3600)
        assertFalse(clock.adjust(after))
        assertEquals(363_600L, time(after))
        // Small steps back, such as reordered frames, are left alone.
        val jitter = fragment(1, 3000, 3600)
        assertFalse(clock.adjust(jitter))
        assertEquals(363_000L, time(jitter))
    }

    @Test
    fun leavesWhatItCannotReadAlone() {
        val clock = FragmentClock(mapOf(1L to 90_000L))
        val garbage = "garbage bytes that are not boxes".toByteArray()
        assertFalse(clock.adjust(garbage))
        assertEquals("garbage bytes that are not boxes", String(garbage))
    }
}
