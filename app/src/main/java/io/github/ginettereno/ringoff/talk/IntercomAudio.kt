package io.github.ginettereno.ringoff.talk

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import java.util.concurrent.Executors

private const val TAG = "RingOffTalk"

/**
 * The phone side of a Talk call, on Android's voice-communication path: the
 * microphone with echo cancellation, the doorbell's voice on the speaker or a
 * headset, and audio focus so a phone call ends the Talk call. Setting up and
 * tearing down run on one thread shared by all calls, so a slow audio service
 * cannot hold up the screen and one call's cleanup cannot undo the next call's
 * setup.
 */
internal class IntercomAudio(context: Context, private val onInterrupted: () -> Unit) {
    private val audio = context.getSystemService(AudioManager::class.java)
    private val main = Handler(Looper.getMainLooper())

    // Set up and torn down on [worker]; the fields are read from the socket and capture threads.
    @Volatile private var stopped = false
    @Volatile private var track: AudioTrack? = null
    private var record: AudioRecord? = null
    private var echo: AcousticEchoCanceler? = null
    private var capture: Thread? = null
    private var previousMode = AudioManager.MODE_NORMAL
    private var modeSet = false
    private var previousSpeaker = false
    private var usingSco = false
    private var focusHeld = false
    private var written = 0L

    private val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
        .setAudioAttributes(voice)
        .setOnAudioFocusChangeListener({ change ->
            // A phone call, or another app taking the audio for good. Ducking for a
            // notification sound is fine.
            if (change == AudioManager.AUDIOFOCUS_LOSS || change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) {
                Log.i(TAG, "Audio focus lost ($change)")
                onInterrupted()
            }
        }, main)
        .build()

    /**
     * Starts the microphone and the speaker. [send] gets each 640-byte packet on the
     * capture thread. Calls back with [IntercomFailure.audioUnavailable] when audio
     * cannot start; afterwards [onInterrupted] reports a lost microphone or focus.
     */
    fun start(send: (ByteArray) -> Unit, done: (IntercomFailure?) -> Unit) {
        worker.execute {
            val failure = try {
                if (stopped) return@execute
                startAudio(send)
                null
            } catch (e: Exception) {
                Log.w(TAG, "Audio did not start: $e")
                stopAudio()
                IntercomFailure.audioUnavailable
            }
            main.post { done(failure) }
        }
    }

    @SuppressLint("MissingPermission") // The call asks for the microphone before it connects.
    private fun startAudio(send: (ByteArray) -> Unit) {
        focusHeld = audio.requestAudioFocus(focus) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        if (!focusHeld) error("audio focus refused")
        previousMode = audio.mode
        audio.mode = AudioManager.MODE_IN_COMMUNICATION
        modeSet = true
        route()
        val packetBytes = 2 * IntercomWire.FRAMES_PER_PACKET
        val recordBuffer = maxOf(
            AudioRecord.getMinBufferSize(IntercomWire.SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT),
            packetBytes * 4,
        )
        val record = AudioRecord(
            MediaRecorder.AudioSource.VOICE_COMMUNICATION, IntercomWire.SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, recordBuffer,
        )
        this.record = record
        if (record.state != AudioRecord.STATE_INITIALIZED) error("microphone unavailable")
        if (AcousticEchoCanceler.isAvailable()) {
            echo = AcousticEchoCanceler.create(record.audioSessionId)?.apply { enabled = true }
        }
        val track = AudioTrack.Builder()
            .setAudioAttributes(voice)
            .setAudioFormat(
                AudioFormat.Builder()
                    .setSampleRate(IntercomWire.SAMPLE_RATE)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .build()
            )
            .setBufferSizeInBytes(
                maxOf(
                    AudioTrack.getMinBufferSize(IntercomWire.SAMPLE_RATE, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT),
                    2 * IntercomWire.MAX_QUEUED_FRAMES,
                )
            )
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()
        if (track.state != AudioTrack.STATE_INITIALIZED) {
            track.release()
            error("speaker unavailable")
        }
        written = 0
        record.startRecording()
        if (record.recordingState != AudioRecord.RECORDSTATE_RECORDING) error("microphone busy")
        track.play()
        this.track = track
        Log.i(TAG, "Audio started: echo canceller ${echo?.enabled == true}, route ${routeName()}")
        capture = Thread({
            val packet = ByteArray(packetBytes)
            while (!stopped) {
                var filled = 0
                while (filled < packetBytes && !stopped) {
                    val count = record.read(packet, filled, packetBytes - filled)
                    if (count <= 0) {
                        if (!stopped) {
                            Log.w(TAG, "Microphone stopped ($count)")
                            main.post(onInterrupted)
                        }
                        return@Thread
                    }
                    filled += count
                }
                if (!stopped) send(packet.copyOf())
            }
        }, "ringoff-talk-capture").apply { start() }
    }

    /** Plays a packet from the doorbell, dropping it when 180 ms are already queued. */
    fun play(pcm: ByteArray) {
        val track = track ?: return
        if (stopped) return
        val frames = pcm.size / 2
        // playbackHeadPosition is an unsigned frame count since play().
        val queued = written - (track.playbackHeadPosition.toLong() and 0xffffffffL)
        if (queued + frames > IntercomWire.MAX_QUEUED_FRAMES) return
        val count = track.write(pcm, 0, pcm.size, AudioTrack.WRITE_NON_BLOCKING)
        if (count > 0) written += count / 2
    }

    fun stop() {
        stopped = true
        worker.execute { stopAudio() }
    }

    private fun stopAudio() {
        capture?.interrupt()
        capture = null
        record?.let {
            runCatching { it.stop() }
            it.release()
        }
        record = null
        echo?.release()
        echo = null
        track?.let {
            runCatching { it.pause(); it.flush() }
            it.release()
        }
        track = null
        unroute()
        if (modeSet) {
            audio.mode = previousMode
            modeSet = false
        }
        if (focusHeld) audio.abandonAudioFocusRequest(focus)
        focusHeld = false
        Log.i(TAG, "Audio stopped")
    }

    /** The speaker, unless a Bluetooth or wired headset is connected. */
    @Suppress("DEPRECATION")
    private fun route() {
        if (Build.VERSION.SDK_INT >= 31) {
            val devices = audio.availableCommunicationDevices
            val choice = devices.firstOrNull { it.type in bluetooth }
                ?: devices.firstOrNull { it.type in wired }
                ?: devices.firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }
            if (choice != null) audio.setCommunicationDevice(choice)
            return
        }
        previousSpeaker = audio.isSpeakerphoneOn
        val outputs = audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
        when {
            outputs.any { it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO } -> {
                audio.isSpeakerphoneOn = false
                audio.startBluetoothSco()
                audio.isBluetoothScoOn = true
                usingSco = true
            }
            outputs.any { it.type in wired } -> audio.isSpeakerphoneOn = false
            else -> audio.isSpeakerphoneOn = true
        }
    }

    @Suppress("DEPRECATION")
    private fun unroute() {
        if (Build.VERSION.SDK_INT >= 31) {
            audio.clearCommunicationDevice()
            return
        }
        if (usingSco) {
            audio.isBluetoothScoOn = false
            audio.stopBluetoothSco()
            usingSco = false
        }
        audio.isSpeakerphoneOn = previousSpeaker
    }

    @Suppress("DEPRECATION")
    private fun routeName(): String = if (Build.VERSION.SDK_INT >= 31) {
        audio.communicationDevice?.type?.toString() ?: "default"
    } else {
        if (usingSco) "bluetooth" else if (audio.isSpeakerphoneOn) "speaker" else "headset"
    }

    private companion object {
        val worker = Executors.newSingleThreadExecutor { Thread(it, "ringoff-talk-audio") }
        val voice: AudioAttributes = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build()
        val bluetooth = buildSet {
            add(AudioDeviceInfo.TYPE_BLUETOOTH_SCO)
            if (Build.VERSION.SDK_INT >= 31) add(AudioDeviceInfo.TYPE_BLE_HEADSET)
        }
        val wired = buildSet {
            add(AudioDeviceInfo.TYPE_WIRED_HEADSET)
            add(AudioDeviceInfo.TYPE_WIRED_HEADPHONES)
            add(AudioDeviceInfo.TYPE_USB_HEADSET)
        }
    }
}
