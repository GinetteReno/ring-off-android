package io.github.ginettereno.ringoff.live

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class MjpegParserTest {
    private fun bytes(vararg values: Int) = ByteArray(values.size) { values[it].toByte() }

    /** A small JPEG-shaped image: an APP1 segment holding a thumbnail with its own end marker, then scan data. */
    private val image = bytes(
        0xff, 0xd8,
        0xff, 0xe1, 0x00, 0x08, 0xff, 0xd8, 0xff, 0xd9, 0x00, 0x00,
        0xff, 0xda, 0x00, 0x04, 0x01, 0x02,
        0x11, 0xff, 0x00, 0x22, 0xff, 0xd3, 0x33, 0xff, 0xff, 0xd9,
    )

    private fun part(jpeg: ByteArray) =
        "--frame\r\nContent-Type: image/jpeg\r\nContent-Length: ${jpeg.size}\r\n\r\n".toByteArray() + jpeg + "\r\n".toByteArray()

    @Test
    fun findsWholeFramesAcrossAnySplit() {
        val stream = part(image) + part(image)
        for (size in listOf(1, 2, 3, 7, stream.size)) {
            val parser = MjpegParser()
            val frames = mutableListOf<ByteArray>()
            stream.toList().chunked(size).forEach { chunk ->
                val data = chunk.toByteArray()
                parser.append(data, data.size) { frames += it }
            }
            assertEquals("chunks of $size", 2, frames.size)
            frames.forEach { assertArrayEquals(image, it) }
        }
    }

    @Test
    fun refusesWhatIsNotAnMjpegStream() {
        val html = ByteArray(9000) { 'a'.code.toByte() }
        assertThrows(MjpegException::class.java) { MjpegParser().append(html, html.size) {} }
        val nested = bytes(0xff, 0xd8, 0xff, 0xd8)
        assertThrows(MjpegException::class.java) { MjpegParser().append(nested, nested.size) {} }
        val badLength = bytes(0xff, 0xd8, 0xff, 0xe0, 0x00, 0x01)
        assertThrows(MjpegException::class.java) { MjpegParser().append(badLength, badLength.size) {} }
    }
}
