package io.github.ginettereno.ringoff.home

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.SystemClock
import android.text.format.DateFormat
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.github.ginettereno.ringoff.clips.ClipSaver
import io.github.ginettereno.ringoff.model.CameraStatus
import io.github.ginettereno.ringoff.model.RingCamera
import io.github.ginettereno.ringoff.model.RingRecording
import io.github.ginettereno.ringoff.net.RingApi
import io.github.ginettereno.ringoff.net.userMessage
import java.io.IOException
import java.time.Instant
import java.util.Date
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

/** The newest picture there is for a camera, and when it was taken. */
class CameraPicture(
    val image: Bitmap,
    /** Null when the server does not say. Ring Off sends no time with its snapshots. */
    val taken: Instant?,
    val source: Source,
    /** The recording the frame came from, so deleting it removes the picture. */
    val clipId: String? = null,
) {
    enum class Source { Snapshot, MotionClip, DingClip, LiveView }
}

data class DeletionProgress(val done: Int, val total: Int)

/**
 * Everything the home screen shows for one signed-in server: cameras, their readings
 * and pictures, and the recorded clips. Lives as long as the session does.
 */
@Stable
class CameraLibrary(
    private val context: Context,
    val api: RingApi,
    /** Whether the server asks for a password, so signing out means something. */
    val passwordProtected: Boolean,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    val saver = ClipSaver(context, scope)

    var cameras by mutableStateOf(emptyList<RingCamera>()); private set
    var recordings by mutableStateOf(emptyList<RingRecording>()); private set
    var cameraError by mutableStateOf<String?>(null); private set
    var recordingError by mutableStateOf<String?>(null); private set
    var deletionError by mutableStateOf<String?>(null); private set
    /** Set while several clips are being deleted. */
    var deletionProgress by mutableStateOf<DeletionProgress?>(null); private set
    /** Days Ring Off keeps clips; null until its settings have been read. */
    var retentionDays by mutableStateOf<Int?>(null); private set
    var loadedCameras by mutableStateOf(false); private set
    var loadedRecordings by mutableStateOf(false); private set
    /** Changes each time the camera list is read, for an alert waiting to open a camera. */
    var cameraRevision by mutableIntStateOf(0); private set
    private var statuses by mutableStateOf(emptyMap<String, CameraStatus>())
    private var pictures by mutableStateOf(emptyMap<String, CameraPicture>())

    private var statusJob: Job? = null
    private var lastStatusAttempt: Long? = null
    private var pictureJob: Job? = null
    private var lastPictureAttempt: Long? = null
    private var picturedCameras = emptyList<RingCamera>()
    private var clipFrames = emptyMap<String, Bitmap>()
    private val unusableClips = mutableSetOf<String>()
    private val deleting = mutableSetOf<String>()
    private var monitoringPictures = false
    private var cameraGeneration = 0
    private var recordingGeneration = 0

    fun close() {
        scope.cancel()
    }

    fun status(camera: RingCamera): CameraStatus? =
        camera.deviceId?.takeIf { it.isNotEmpty() }?.let { statuses[it.lowercase()] }

    fun picture(camera: RingCamera): CameraPicture? = pictures[camera.id]

    fun name(deviceId: String): String =
        cameras.firstOrNull { it.deviceId == deviceId || it.id == deviceId }?.name ?: deviceId

    /** Pull to refresh: cameras, previews, readings and events. */
    suspend fun refreshAll() = coroutineScope {
        deletionError = null
        launch { refreshRecordingSettings() }
        launch { refreshCameras() }
        refreshRecordings()
    }

    suspend fun refreshCameras() = coroutineScope {
        launch { refreshStatuses() }
        refreshCameraList()
        refreshPictures()
    }

    suspend fun refreshCameraList() {
        val generation = ++cameraGeneration
        try {
            val result = api.cameras()
            if (generation != cameraGeneration) return
            cameras = result
            cameraError = null
            cameraRevision++
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (generation != cameraGeneration) return
            cameraError = e.userMessage()
        }
        loadedCameras = true
    }

    // Readings

    /**
     * Polls the readings every 30 seconds while the caller runs. The home screen and the
     * live view hand off the same schedule, and pull to refresh can join a request in flight.
     */
    suspend fun monitorCameraStatuses() {
        while (true) {
            val last = lastStatusAttempt
            if (last != null) {
                delay((last + STATUS_INTERVAL - SystemClock.elapsedRealtime()).coerceAtLeast(0))
                // A manual refresh may have moved the next poll while this slept.
                if (last != lastStatusAttempt) continue
            }
            refreshStatuses()
        }
    }

    fun pauseCameraStatuses() {
        statusJob?.cancel()
        statusJob = null
        lastStatusAttempt = null
    }

    private suspend fun refreshStatuses() {
        statusJob?.takeIf { it.isActive }?.let { it.join(); return }
        lastStatusAttempt = SystemClock.elapsedRealtime()
        val job = scope.launch {
            // Keep the last readings through a failed request: the overlay says when the
            // camera reported them.
            val readings = try { api.cameraStatuses() } catch (e: CancellationException) { throw e } catch (_: Exception) { null }
            if (readings != null && readings != statuses) statuses = readings
        }
        statusJob = job
        job.join()
    }

    // Pictures

    /**
     * Ring Off can't announce a new picture, so look again every minute while the previews
     * are on screen. Neither source wakes the doorbell.
     */
    suspend fun monitorPictures() {
        monitoringPictures = true
        try {
            while (true) {
                val last = lastPictureAttempt
                if (last != null && picturedCameras == cameras) {
                    delay((last + PICTURE_INTERVAL - SystemClock.elapsedRealtime()).coerceAtLeast(0))
                    if (last != lastPictureAttempt) continue
                }
                refreshPictures()
            }
        } finally {
            monitoringPictures = false
        }
    }

    fun pausePictures() {
        pictureJob?.cancel()
        pictureJob = null
        lastPictureAttempt = null
    }

    suspend fun refreshPictures() {
        val running = pictureJob?.takeIf { it.isActive }
        if (running != null && picturedCameras == cameras) {
            running.join()
            return
        }
        // A changed camera list replaces a request already in flight.
        running?.cancel()
        lastPictureAttempt = SystemClock.elapsedRealtime()
        val wanted = cameras
        picturedCameras = wanted
        val job = scope.launch {
            if (wanted.isNotEmpty()) refreshRecordings()
            val found = mutableMapOf<String, List<CameraPicture>>()
            val frames = mutableMapOf<String, Bitmap>()
            for (camera in wanted) {
                val choices = mutableListOf<CameraPicture>()
                var unreachable = false
                try {
                    api.snapshot(camera)?.let { snapshot ->
                        decodePicture(snapshot.data)?.let { choices += CameraPicture(it, snapshot.taken, CameraPicture.Source.Snapshot) }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    unreachable = true
                }
                newestFrame(camera, frames)?.let { (clip, frame) ->
                    val source = if (clip.isDoorbell) CameraPicture.Source.DingClip else CameraPicture.Source.MotionClip
                    choices += CameraPicture(frame, clip.created, source, clip.id)
                }
                // Keep the old picture when the server can't be reached.
                if (choices.isNotEmpty() || !unreachable) found[camera.id] = choices
            }
            // A clip deleted while this ran must not come back as a preview.
            val listed = recordings.mapTo(HashSet()) { it.id }
            clipFrames = frames.filterKeys { it in listed }
            val next = pictures.toMutableMap()
            for ((id, choices) in found) {
                val live = pictures[id]?.takeIf { it.source == CameraPicture.Source.LiveView }
                val current = choices.filter { picture -> picture.clipId?.let { it in listed } ?: true }
                val best = newest(current + listOfNotNull(live))
                if (best == null) next.remove(id) else next[id] = best
            }
            pictures = next
        }
        pictureJob = job
        job.join()
    }

    /**
     * The live view's frames are the freshest pictures there are, and the camera is
     * already awake for them. Takes at most one every 10 seconds.
     */
    fun rememberLiveFrame(frame: Bitmap, camera: RingCamera) {
        val shown = pictures[camera.id]
        if (shown?.source == CameraPicture.Source.LiveView && shown.taken?.isAfter(Instant.now().minusSeconds(10)) == true) return
        pictures = pictures + (camera.id to CameraPicture(frame, Instant.now(), CameraPicture.Source.LiveView))
    }

    /**
     * The motion and ding clips are the freshest pictures a battery doorbell gives without
     * a Ring subscription. The newest clip may still be recording.
     */
    private suspend fun newestFrame(camera: RingCamera, frames: MutableMap<String, Bitmap>): Pair<RingRecording, Bitmap>? {
        val id = camera.deviceId?.lowercase()?.takeIf { it.isNotEmpty() } ?: return null
        val clips = recordings.filter { it.deviceId.lowercase() == id && it.id !in unusableClips }
        for (clip in clips.take(2)) {
            (clipFrames[clip.id] ?: frames[clip.id])?.let { frame ->
                frames[clip.id] = frame
                return clip to frame
            }
            try {
                val frame = api.lastFrame(clip)
                frames[clip.id] = frame
                return clip to frame
            } catch (e: CancellationException) {
                throw e
            } catch (_: IOException) {
                // The server couldn't be read: that says nothing about the clip.
            } catch (_: Exception) {
                // A clip finished minutes ago that still won't decode never will.
                if (clip.created.isBefore(Instant.now().minusSeconds(180))) unusableClips += clip.id
            }
        }
        return null
    }

    // Recordings

    suspend fun refreshRecordings() {
        val generation = ++recordingGeneration
        try {
            val result = api.recordings()
            if (generation != recordingGeneration) return
            recordings = result.filter { it.id !in deleting }
            recordingError = null
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (generation != recordingGeneration) return
            recordingError = e.userMessage()
        }
        loadedRecordings = true
    }

    /** Keeps the last value when the settings can't be read. Never writes them. */
    suspend fun refreshRecordingSettings() {
        val settings = try { api.recordingSettings() } catch (e: CancellationException) { throw e } catch (_: Exception) { return }
        retentionDays = settings.retentionDays
    }

    /**
     * Clips leave the list at once and come back if Ring Off refuses. Ring Off has no bulk
     * delete, so a few requests run at a time.
     */
    fun delete(clips: List<RingRecording>) {
        val chosen = clips.filter { it.id !in deleting }
        if (chosen.isEmpty()) return
        val ids = chosen.mapTo(HashSet()) { it.id }
        deleting += ids
        deletionError = null
        recordings = recordings.filter { it.id !in ids }
        clipFrames = clipFrames.filterKeys { it !in ids }
        unusableClips -= ids
        var droppedPicture = false
        val fromClip = { picture: CameraPicture -> picture.clipId?.let { it in ids } == true }
        if (pictures.values.any(fromClip)) {
            pictures = pictures.filterValues { !fromClip(it) }
            lastPictureAttempt = null // The previews look for the next picture when shown.
            droppedPicture = true
        }
        val counted = chosen.size > 1
        if (counted) {
            val progress = deletionProgress ?: DeletionProgress(0, 0)
            deletionProgress = progress.copy(total = progress.total + chosen.size)
        }
        scope.launch {
            val failures = mutableListOf<Pair<RingRecording, Exception>>()
            val gate = Semaphore(4)
            coroutineScope {
                for (clip in chosen) launch {
                    gate.withPermit {
                        try {
                            api.deleteRecording(clip)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            failures += clip to e
                        }
                        if (counted) deletionProgress = deletionProgress?.let { it.copy(done = it.done + 1) }
                    }
                }
            }
            deleting -= ids
            deletionProgress?.let { if (it.done >= it.total) deletionProgress = null }
            // A list read while the delete ran may still contain the clips.
            recordingGeneration++
            // A preview on screen shows the next picture now rather than at the next poll.
            if (droppedPicture && monitoringPictures) launch { refreshPictures() }
            val (first, error) = failures.firstOrNull() ?: return@launch
            val restored = failures.map { it.first }.filter { clip -> recordings.none { it.id == clip.id } }
            recordings = (recordings + restored).sortedByDescending { it.created }
            val reason = error.userMessage()
            deletionError = if (chosen.size == 1) {
                "Couldn’t delete the clip from ${DateFormat.getTimeFormat(context).format(Date.from(first.created))}. $reason"
            } else if (failures.size == chosen.size) {
                "None of the ${chosen.size} clips could be deleted. $reason"
            } else {
                "${failures.size} of ${chosen.size} clips couldn’t be deleted. $reason"
            }
        }
    }

    private suspend fun decodePicture(data: ByteArray): Bitmap? = withContext(Dispatchers.Default) {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(data, 0, data.size, bounds)
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= 1280) sample *= 2
        BitmapFactory.decodeByteArray(data, 0, data.size, BitmapFactory.Options().apply { inSampleSize = sample })
    }

    private companion object {
        const val STATUS_INTERVAL = 30_000L
        const val PICTURE_INTERVAL = 60_000L

        /** A picture whose time is known wins over one whose time isn't. */
        fun newest(choices: List<CameraPicture>): CameraPicture? = choices.maxByOrNull { it.taken ?: Instant.MIN }
    }
}
