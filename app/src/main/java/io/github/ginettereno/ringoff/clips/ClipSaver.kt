package io.github.ginettereno.ringoff.clips

import android.content.ContentValues
import android.content.Context
import android.media.MediaScannerConnection
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.annotation.RequiresApi
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.github.ginettereno.ringoff.model.RingRecording
import io.github.ginettereno.ringoff.net.RingApi
import io.github.ginettereno.ringoff.net.RingApiException
import io.github.ginettereno.ringoff.net.userMessage
import java.io.File
import java.io.FileOutputStream
import java.io.FilterOutputStream
import java.io.IOException
import java.io.OutputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Saves Ring Off clips to the phone's shared video collection (Movies/Ring Off). One
 * clip at a time; the home screen and the clip player show the same progress.
 */
@Stable
class ClipSaver(private val context: Context, private val scope: CoroutineScope) {
    sealed interface Phase {
        /** [fraction] is null while the size is unknown. */
        data class Downloading(val fraction: Float?) : Phase
        data object Saved : Phase
    }

    data class Failure(val message: String, val offersSettings: Boolean = false)

    var phase by mutableStateOf<Phase?>(null); private set
    var failure by mutableStateOf<Failure?>(null)
    private var work by mutableStateOf<Job?>(null)

    val busy: Boolean get() = work != null

    /** On Android 8 and 9 the caller asks for storage access first; see [needsStoragePermission]. */
    fun save(clip: RingRecording, api: RingApi, onGone: suspend () -> Unit) {
        if (work != null) return
        failure = null
        phase = Phase.Downloading(0f)
        work = scope.launch {
            try {
                store(clip, api)
                work = null
                phase = Phase.Saved
                delay(2_500)
                if (phase == Phase.Saved) phase = null
            } catch (e: CancellationException) {
                work = null
                phase = null
                throw e
            } catch (e: Exception) {
                work = null
                phase = null
                val gone = e is RingApiException.Rejected && e.status == 404
                failure = when {
                    gone -> Failure("This clip is no longer on your Ring Off server.")
                    e is StorageFailure -> Failure("The clip couldn’t be stored on this phone. Check that there is space for it.")
                    else -> Failure("The clip couldn’t be downloaded. " + e.userMessage())
                }
                if (gone) onGone()
            }
        }
    }

    fun cancel() {
        work?.cancel()
    }

    fun storageDenied() {
        failure = Failure("Ring Off isn’t allowed to save videos on this phone. You can allow it in Settings.", offersSettings = true)
    }

    private suspend fun store(clip: RingRecording, api: RingApi) {
        var shown = -1f
        val progress = { fraction: Float? ->
            // Main-thread updates at most once per percent.
            if (fraction == null || fraction - shown >= 0.01f || fraction >= 1f) {
                shown = fraction ?: shown
                scope.launch { if (phase is Phase.Downloading) phase = Phase.Downloading(fraction) }
            }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) storeInMediaStore(clip, api, progress) else storeInMovies(clip, api, progress)
    }

    @RequiresApi(Build.VERSION_CODES.Q)
    private suspend fun storeInMediaStore(clip: RingRecording, api: RingApi, progress: (Float?) -> Unit) {
        val resolver = context.contentResolver
        val collection = MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val details = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, clip.filename)
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            put(MediaStore.Video.Media.RELATIVE_PATH, Environment.DIRECTORY_MOVIES + "/" + FOLDER)
            put(MediaStore.Video.Media.DATE_TAKEN, clip.created.toEpochMilli())
            put(MediaStore.Video.Media.IS_PENDING, 1)
        }
        val item = withContext(Dispatchers.IO) { resolver.insert(collection, details) } ?: throw StorageFailure(null)
        try {
            withContext(Dispatchers.IO) {
                val out = resolver.openOutputStream(item) ?: throw StorageFailure(null)
                Guarded(out).use { api.downloadClip(clip, it, progress) }
                resolver.update(item, ContentValues().apply { put(MediaStore.Video.Media.IS_PENDING, 0) }, null, null)
            }
        } catch (e: Throwable) {
            withContext(NonCancellable + Dispatchers.IO) { runCatching { resolver.delete(item, null, null) } }
            throw e
        }
    }

    /** Android 8 and 9: write the file into the shared Movies folder and have it indexed. */
    @Suppress("DEPRECATION")
    private suspend fun storeInMovies(clip: RingRecording, api: RingApi, progress: (Float?) -> Unit) {
        val folder = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MOVIES), FOLDER)
        val file = withContext(Dispatchers.IO) {
            if (!folder.isDirectory && !folder.mkdirs()) throw StorageFailure(null)
            val base = clip.filename.substringBeforeLast('.')
            generateSequence(1) { it + 1 }
                .map { if (it == 1) File(folder, clip.filename) else File(folder, "$base ($it).mp4") }
                .first { !it.exists() }
        }
        try {
            withContext(Dispatchers.IO) {
                val out = try { FileOutputStream(file) } catch (e: IOException) { throw StorageFailure(e) }
                Guarded(out).use { api.downloadClip(clip, it, progress) }
            }
        } catch (e: Throwable) {
            withContext(NonCancellable + Dispatchers.IO) { file.delete() }
            throw e
        }
        MediaScannerConnection.scanFile(context, arrayOf(file.path), arrayOf("video/mp4"), null)
    }

    /** Marks a failed write as the phone's problem rather than the download's. */
    private class Guarded(out: OutputStream) : FilterOutputStream(out) {
        override fun write(b: ByteArray, off: Int, len: Int) {
            try {
                out.write(b, off, len)
            } catch (e: IOException) {
                throw StorageFailure(e)
            }
        }

        override fun close() {
            try {
                out.close()
            } catch (e: IOException) {
                throw StorageFailure(e)
            }
        }
    }

    private class StorageFailure(cause: IOException?) : IOException("Storage failed", cause)

    companion object {
        const val FOLDER = "Ring Off"

        /** Android 8 and 9 need storage access to add to the shared Movies folder. */
        val needsStoragePermission: Boolean get() = Build.VERSION.SDK_INT < Build.VERSION_CODES.Q
    }
}
