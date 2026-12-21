package io.github.ginettereno.ringoff.live

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.util.concurrent.TimeUnit

/** Why Ring Off's MJPEG feed stopped, worded for the person watching. */
internal class MjpegException(val reason: Reason) : IOException(reason.message) {
    enum class Reason(val message: String) {
        SignInRequired("Sign in to your Ring Off server again."),
        Unavailable("The camera is unavailable. Check that it is online and try again."),
        InvalidStream("The server returned an unreadable camera stream."),
        Ended("The camera stopped streaming."),
    }
}

/**
 * Finds whole JPEG images in a multipart/x-mixed-replace body. The JPEG segment
 * lengths let it skip embedded thumbnails without mistaking an inner
 * end-of-image marker for the end of the frame.
 */
internal class MjpegParser {
    private var data = ByteArray(256 * 1024)
    private var start = 0
    private var end = 0

    /** Where the scan continues, from [start]; -1 while looking for the start of an image. */
    private var offset = -1

    fun append(chunk: ByteArray, count: Int, onFrame: (ByteArray) -> Unit) {
        reserve(count)
        System.arraycopy(chunk, 0, data, end, count)
        end += count
        while (end > start) {
            if (offset < 0) {
                val image = startOfImage()
                if (image < 0) {
                    if (end - start > 8192) throw invalid()
                    return
                }
                start = image
                offset = 2
            }
            val held = end - start
            if (offset >= held) return
            var marker = -1
            for (i in start + offset until end) {
                if (data[i] == 0xff.toByte()) {
                    marker = i - start
                    break
                }
            }
            if (marker < 0) {
                if (held > MAX_FRAME) throw invalid()
                offset = held
                return
            }
            if (marker >= MAX_FRAME) throw invalid()
            offset = marker
            if (marker + 1 >= held) return
            when (byte(marker + 1)) {
                0xd9 -> { // End of image.
                    val frameEnd = marker + 2
                    onFrame(data.copyOfRange(start, start + frameEnd))
                    start += frameEnd
                    offset = -1
                }
                0xff -> offset = marker + 1 // Padding before a marker.
                0x00, 0x01, in 0xd0..0xd7 -> offset = marker + 2 // Escaped byte, TEM and restart markers.
                0xd8 -> throw invalid() // Nested image outside a length-delimited segment.
                else -> {
                    if (marker + 3 >= held) return
                    val length = byte(marker + 2) * 256 + byte(marker + 3)
                    if (length < 2) throw invalid()
                    val next = marker + 2 + length
                    if (next > MAX_FRAME) throw invalid()
                    offset = next
                }
            }
        }
    }

    private fun byte(at: Int) = data[start + at].toInt() and 0xff

    private fun startOfImage(): Int {
        for (i in start until end - 1) {
            if (data[i] == 0xff.toByte() && data[i + 1] == 0xd8.toByte()) return i
        }
        return -1
    }

    private fun reserve(count: Int) {
        if (end + count <= data.size) return
        val held = end - start
        if (start > 0) {
            System.arraycopy(data, start, data, 0, held)
            start = 0
            end = held
        }
        if (end + count > data.size) data = data.copyOf(maxOf(data.size * 2, end + count))
    }

    private fun invalid() = MjpegException(MjpegException.Reason.InvalidStream)

    private companion object {
        const val MAX_FRAME = 12 * 1024 * 1024
    }
}

/**
 * Plays Ring Off's MJPEG feed, handing each decoded frame to [onFrame] until the
 * feed fails or the caller is cancelled. A cancelled call closes the connection.
 */
internal suspend fun playMjpeg(client: OkHttpClient, request: Request, onFrame: (Bitmap) -> Unit) {
    // Battery cameras may take a full minute to wake, even on the LAN.
    val feed = client.newBuilder().readTimeout(90, TimeUnit.SECONDS).callTimeout(0, TimeUnit.SECONDS).build()
    val call = feed.newCall(request)
    coroutineScope {
        // A blocked read ignores cancellation; cancelling the call ends it.
        val closer = launch {
            try {
                awaitCancellation()
            } finally {
                call.cancel()
            }
        }
        try {
            withContext(Dispatchers.IO) { read(call.execute(), onFrame) }
        } finally {
            closer.cancel()
        }
    }
}

private suspend fun read(response: Response, onFrame: (Bitmap) -> Unit): Nothing {
    response.use {
        when {
            it.code == 401 || it.code == 403 -> throw MjpegException(MjpegException.Reason.SignInRequired)
            !it.isSuccessful -> throw MjpegException(MjpegException.Reason.Unavailable)
        }
        val type = it.body.contentType()?.let { t -> "${t.type}/${t.subtype}".lowercase() }
        if (type != "multipart/x-mixed-replace" && type != "image/jpeg") {
            throw MjpegException(MjpegException.Reason.InvalidStream)
        }
        val parser = MjpegParser()
        val chunk = ByteArray(16 * 1024)
        var delivered = false
        val source = it.body.byteStream()
        try {
            while (true) {
                currentCoroutineContext().ensureActive()
                val count = source.read(chunk)
                if (count < 0) break
                parser.append(chunk, count) { jpeg ->
                    onFrame(decodeJpeg(jpeg) ?: throw MjpegException(MjpegException.Reason.InvalidStream))
                    delivered = true
                }
            }
        } catch (e: IOException) {
            if (e is MjpegException) throw e
            currentCoroutineContext().ensureActive()
            throw MjpegException(if (delivered) MjpegException.Reason.Ended else MjpegException.Reason.Unavailable)
        }
        throw MjpegException(if (delivered) MjpegException.Reason.Ended else MjpegException.Reason.Unavailable)
    }
}

/** Decodes a frame at no more than 2048 pixels on its longer side. */
internal fun decodeJpeg(jpeg: ByteArray): Bitmap? {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, bounds)
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
    var sample = 1
    while (maxOf(bounds.outWidth, bounds.outHeight) / sample > 2048) sample *= 2
    return BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, BitmapFactory.Options().apply { inSampleSize = sample })
}
