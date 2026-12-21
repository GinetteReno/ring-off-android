package io.github.ginettereno.ringoff.net

import android.media.MediaDataSource
import java.io.IOException
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * Lets MediaMetadataRetriever read a clip over HTTP through the app's client, a block at
 * a time with Range requests, so finding the last frame reads only the parts it needs.
 */
internal class HttpRangeSource(private val client: OkHttpClient, private val url: HttpUrl) : MediaDataSource() {
    /** The first network failure, so the caller can tell an unreachable server from a bad clip.
     * An HTTP error is not one: it says something about the clip. */
    @Volatile
    var failure: IOException? = null
        private set

    @Volatile
    private var closed = false
    private var size = -2L
    private val blocks = LinkedHashMap<Long, ByteArray>(16, 0.75f, true)

    @Synchronized
    override fun getSize(): Long {
        if (size == -2L) {
            size = try {
                fetch(0, 0)?.first ?: -1
            } catch (e: IOException) {
                failure = failure ?: e
                -1
            }
        }
        return size
    }

    @Synchronized
    override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int {
        if (closed || size <= 0) return if (size == 0) 0 else -1
        val total = getSize()
        if (total in 0..position) return -1
        var copied = 0
        while (copied < size) {
            val at = position + copied
            if (total in 0..at) break
            val index = at / BLOCK
            val block = blocks[index] ?: load(index) ?: break
            val within = (at - index * BLOCK).toInt()
            if (within >= block.size) break
            val count = minOf(size - copied, block.size - within)
            System.arraycopy(block, within, buffer, offset + copied, count)
            copied += count
        }
        return if (copied == 0) -1 else copied
    }

    override fun close() {
        closed = true
    }

    private fun load(index: Long): ByteArray? {
        val data = try {
            fetch(index * BLOCK, index * BLOCK + BLOCK - 1)?.second
        } catch (e: IOException) {
            failure = failure ?: e
            null
        } ?: return null
        blocks[index] = data
        while (blocks.size > MAX_BLOCKS) blocks.remove(blocks.keys.first())
        return data
    }

    /** The total size and the bytes from [start] to [end], or null if the server sent none. */
    private fun fetch(start: Long, end: Long): Pair<Long, ByteArray>? {
        val request = Request.Builder().url(url).header("Range", "bytes=$start-$end").build()
        client.newCall(request).execute().use { response ->
            when (response.code) {
                206 -> {
                    val total = response.header("Content-Range")?.substringAfterLast('/')?.toLongOrNull() ?: -1
                    return total to response.body.bytes()
                }
                // The server ignored the range: keep only the part that was asked for.
                200 -> {
                    val all = response.body.bytes()
                    if (start >= all.size) return all.size.toLong() to ByteArray(0)
                    return all.size.toLong() to all.copyOfRange(start.toInt(), minOf(all.size, (end + 1).toInt()))
                }
                else -> return null
            }
        }
    }

    private companion object {
        const val BLOCK = 256L * 1024
        const val MAX_BLOCKS = 12
    }
}
