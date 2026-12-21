package io.github.ginettereno.ringoff.live

import android.content.Context
import android.graphics.Bitmap
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.PixelCopy
import android.view.SurfaceView
import androidx.annotation.OptIn
import androidx.core.graphics.createBitmap
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.Tracks
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import androidx.media3.extractor.ExtractorsFactory
import androidx.media3.extractor.mp4.FragmentedMp4Extractor
import androidx.media3.extractor.text.SubtitleParser
import kotlinx.coroutines.delay
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.InterruptedIOException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.min
import android.media.AudioAttributes as PlatformAudioAttributes

private const val TAG = "RingOffLive"

internal sealed interface LiveEvent {
    data object Playing : LiveEvent
    data class Sound(val available: Boolean) : LiveEvent
    data class Size(val width: Int, val height: Int) : LiveEvent
    class Frame(val bitmap: Bitmap) : LiveEvent
}

/**
 * Plays go2rtc's stream from Ring Off's /ws/video socket with Media3: the socket's
 * messages, joined, are one fragmented MP4 stream. Media3 plays at the pace the
 * data arrives, so delay that builds up (a burst after a stall) is played off at
 * a higher speed. A picture that stops changing, or any failure but a refused
 * sign-in, ends [run] with [LiveEnd.Fallback] so the caller can switch to MJPEG.
 */
@OptIn(UnstableApi::class)
internal class LivePlayer(
    private val context: Context,
    client: OkHttpClient,
    private val request: Request,
) {
    private val client = client.newBuilder().readTimeout(0, TimeUnit.SECONDS).build()
    private val audio = context.getSystemService(AudioManager::class.java)
    private val main = Handler(Looper.getMainLooper())

    // Used on the main thread only.
    private var player: ExoPlayer? = null
    private var audible = true
    private var focusHeld = false
    private var focusLost = false
    private val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
        .setAudioAttributes(
            PlatformAudioAttributes.Builder()
                .setUsage(PlatformAudioAttributes.USAGE_MEDIA)
                .setContentType(PlatformAudioAttributes.CONTENT_TYPE_MOVIE)
                .build()
        )
        .setOnAudioFocusChangeListener({ change ->
            // A Talk call or a phone call takes the sound; it comes back afterwards.
            focusLost = change < 0
            applyVolume()
        }, main)
        .build()

    /** Sound on or off. Off while the speaker button is off and while Talk is active. */
    fun setAudible(value: Boolean) {
        audible = value
        applyVolume()
    }

    private fun applyVolume() {
        val player = player
        if (player != null && audible && !focusHeld) {
            focusHeld = audio.requestAudioFocus(focus) != AudioManager.AUDIOFOCUS_REQUEST_FAILED
            focusLost = false
        } else if ((player == null || !audible) && focusHeld) {
            audio.abandonAudioFocusRequest(focus)
            focusHeld = false
        }
        player?.volume = if (audible && !focusLost) 1f else 0f
    }

    /** Plays until cancelled or the stream fails; see the class comment. Call on the main thread. */
    suspend fun run(surfaceView: SurfaceView, events: (LiveEvent) -> Unit) {
        val socket = LiveSocket(client, request)
        val player = ExoPlayer.Builder(context)
            .setLoadControl(
                DefaultLoadControl.Builder()
                    // Start as soon as there is a picture; hold up to 30 s if the display falls behind.
                    .setBufferDurationsMs(500, 30_000, 100, 100)
                    .setPrioritizeTimeOverSizeThresholds(true)
                    .build()
            )
            .build()
        this.player = player
        val started = SystemClock.elapsedRealtime()
        val lastFrameAt = AtomicLong(0)
        var error: PlaybackException? = null
        try {
            // Media3's own focus handling would pause the picture along with the sound.
            player.setAudioAttributes(
                AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(),
                false,
            )
            applyVolume()
            player.setVideoSurfaceView(surfaceView)
            player.setVideoFrameMetadataListener { _, _, _, _ -> lastFrameAt.set(SystemClock.elapsedRealtime()) }
            player.addListener(object : Player.Listener {
                override fun onPlayerError(e: PlaybackException) {
                    error = e
                }

                override fun onTracksChanged(tracks: Tracks) {
                    events(LiveEvent.Sound(tracks.containsType(C.TRACK_TYPE_AUDIO)))
                }

                override fun onVideoSizeChanged(videoSize: VideoSize) {
                    if (videoSize.width > 0 && videoSize.height > 0) {
                        events(LiveEvent.Size(videoSize.width, videoSize.height))
                    }
                }
            })
            val noRetry = object : DefaultLoadErrorHandlingPolicy() {
                override fun getRetryDelayMsFor(loadErrorInfo: LoadErrorHandlingPolicy.LoadErrorInfo) = C.TIME_UNSET
            }
            player.setMediaSource(
                ProgressiveMediaSource.Factory(
                    { SocketDataSource(socket) },
                    ExtractorsFactory { arrayOf(FragmentedMp4Extractor(SubtitleParser.Factory.UNSUPPORTED)) },
                ).setLoadErrorHandlingPolicy(noRetry).createMediaSource(MediaItem.fromUri(Uri.EMPTY))
            )
            player.prepare()
            player.play()
            watch(player, socket, started, lastFrameAt, { error }, surfaceView, events)
        } finally {
            socket.close()
            this.player = null
            player.release()
            applyVolume()
        }
    }

    private suspend fun watch(
        player: ExoPlayer,
        socket: LiveSocket,
        started: Long,
        lastFrameAt: AtomicLong,
        error: () -> PlaybackException?,
        surfaceView: SurfaceView,
        events: (LiveEvent) -> Unit,
    ): Nothing {
        var playing = false
        var speed = 1f
        var lastPreview = 0L
        var lastReport = 0L
        while (true) {
            delay(250)
            socket.end?.let { throw it }
            error()?.let { throw LiveEnd.Fallback("unreadable stream: ${it.errorCodeName}") }
            if (player.playbackState == Player.STATE_ENDED) throw LiveEnd.Fallback("stream ended")
            val now = SystemClock.elapsedRealtime()
            val shown = lastFrameAt.get()
            val data = socket.lastDataAt
            // A sleeping doorbell normally sends its first picture within a few seconds.
            // Past that, MJPEG waits out a slow wake as it always has.
            if (shown == 0L && now - started > 15_000) throw LiveEnd.Fallback("no picture after 15 s")
            if (shown != 0L && now - shown > 5_000 && data != 0L && now - data < 2_000) {
                throw LiveEnd.Fallback("picture frozen while the stream is arriving")
            }
            if (data != 0L && now - data > 15_000) throw LiveEnd.Fallback("stream stopped arriving")
            if (shown != 0L && !playing) {
                playing = true
                Log.i(TAG, "First frame after ${now - started} ms")
                events(LiveEvent.Playing)
            }
            // What has arrived but not played yet is how far behind live the picture is.
            val behind = player.totalBufferedDuration
            val next = when {
                behind > 4_000 -> 3f
                behind > 2_000 -> maxOf(speed, 2f)
                behind > 1_000 -> maxOf(speed, 1.5f)
                behind < 300 -> 1f
                else -> speed
            }
            if (next != speed) {
                speed = next
                player.playbackParameters = PlaybackParameters(speed)
                Log.i(TAG, "Live: $behind ms behind, playing at ${speed}x")
            }
            if (now - lastReport > 10_000) {
                lastReport = now
                Log.i(TAG, "Live: $behind ms behind at ${speed}x")
            }
            // The camera list keeps the picture of the last live view.
            if (playing && now - lastPreview > 3_000) {
                lastPreview = now
                copyPicture(surfaceView) { events(LiveEvent.Frame(it)) }
            }
        }
    }
}

/** Hands the socket's messages to Media3 as one stream of unknown length. */
@OptIn(UnstableApi::class)
private class SocketDataSource(private val socket: LiveSocket) : BaseDataSource(true) {
    private var chunk: ByteArray? = null
    private var position = 0
    private var spec: DataSpec? = null

    override fun open(dataSpec: DataSpec): Long {
        transferInitializing(dataSpec)
        spec = dataSpec
        transferStarted(dataSpec)
        return C.LENGTH_UNSET.toLong()
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        var current = chunk
        while (current == null || position >= current.size) {
            current = try {
                socket.take(100)
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
                throw InterruptedIOException()
            }
            if (current == null && socket.end != null) return C.RESULT_END_OF_INPUT
            chunk = current
            position = 0
        }
        val count = min(length, current.size - position)
        System.arraycopy(current, position, buffer, offset, count)
        position += count
        bytesTransferred(count)
        return count
    }

    override fun getUri(): Uri? = spec?.uri

    override fun close() {
        if (spec != null) {
            spec = null
            transferEnded()
        }
    }
}

/** A copy of what the surface shows, at most 960 pixels across, for the camera list. */
private fun copyPicture(view: SurfaceView, deliver: (Bitmap) -> Unit) {
    if (!view.holder.surface.isValid || view.width == 0 || view.height == 0) return
    val scale = min(1f, 960f / maxOf(view.width, view.height))
    val bitmap = createBitmap((view.width * scale).toInt().coerceAtLeast(1), (view.height * scale).toInt().coerceAtLeast(1))
    PixelCopy.request(view, bitmap, { result ->
        if (result == PixelCopy.SUCCESS) deliver(bitmap) else bitmap.recycle()
    }, Handler(Looper.getMainLooper()))
}
