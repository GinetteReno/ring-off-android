package io.github.ginettereno.ringoff

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import io.github.ginettereno.ringoff.alerts.Alerts
import io.github.ginettereno.ringoff.home.CameraLibrary
import io.github.ginettereno.ringoff.model.RingCamera
import io.github.ginettereno.ringoff.model.RingRecording
import io.github.ginettereno.ringoff.net.RingApi
import io.github.ginettereno.ringoff.net.userMessage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/** What covers the home screen, if anything. */
sealed interface Presentation {
    data object Settings : Presentation
    data class Live(val camera: RingCamera) : Presentation
    data class Clip(val recording: RingRecording) : Presentation
}

/** The server connection: address, sign-in, the session's library, and what is on screen. */
class AppModel(application: Application) : AndroidViewModel(application) {
    private val app get() = getApplication<Application>()

    var address by mutableStateOf(RingApi.savedAddress(application).orEmpty()); private set
    var library by mutableStateOf<CameraLibrary?>(null); private set
    var restoring by mutableStateOf(address.isNotEmpty()); private set
    var busy by mutableStateOf(false); private set
    var needsPassword by mutableStateOf(false); private set
    var errorMessage by mutableStateOf<String?>(null); private set
    var presentation by mutableStateOf<Presentation?>(null)

    /** A camera from a tapped alert, waiting for the cameras to load. */
    private var pendingCameraId by mutableStateOf<String?>(null)
    private var expiryWatch: Job? = null

    init {
        if (restoring) {
            viewModelScope.launch {
                connect(password = "")
                restoring = false
            }
        }
        viewModelScope.launch {
            snapshotFlow { Triple(pendingCameraId, library, library?.let { it.loadedCameras to it.cameraRevision }) }.collect { openPendingCamera() }
        }
    }

    fun editAddress(text: String) {
        address = text
        if (!busy) {
            needsPassword = false
            errorMessage = null
        }
    }

    fun submit(password: String) {
        viewModelScope.launch { connect(password) }
    }

    private suspend fun connect(password: String) {
        if (busy) return
        busy = true
        errorMessage = null
        try {
            val api = RingApi(app, RingApi.serverUrl(address))
            val status = api.authStatus()
            if (status.authRequired && !status.authenticated) {
                needsPassword = true
                if (password.isEmpty()) return
                api.login(password)
            }
            address = api.address
            RingApi.saveAddress(app, address)
            needsPassword = false
            open(CameraLibrary(app, api, passwordProtected = status.authRequired))
            // Hands the new session to the alerts connection when alerts are on.
            if (Alerts.isEnabled(app)) Alerts.setEnabled(app, true, api)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            errorMessage = e.userMessage()
        } finally {
            busy = false
        }
    }

    private fun open(next: CameraLibrary) {
        library?.close()
        library = next
        presentation = null
        expiryWatch?.cancel()
        expiryWatch = viewModelScope.launch {
            next.api.sessionExpired.first { it }
            requireLogin(next)
        }
    }

    /** Ring Off refused the session: sign in again to the same server. */
    fun requireLogin(expired: CameraLibrary) {
        if (library !== expired) return
        expired.api.forgetSession()
        close()
        needsPassword = true
        errorMessage = "Your session expired. Sign in to Ring Off again."
    }

    fun signOut() {
        val current = library ?: return
        close()
        needsPassword = current.passwordProtected
        errorMessage = null
        viewModelScope.launch {
            // Google push ends with the session, so the relay hears of it first.
            runCatching { Alerts.signedOut(app, current.api) }
            // logout() forgets the session even when the server can't be reached.
            runCatching { current.api.logout() }
        }
    }

    fun changeServer() {
        val current = library
        Alerts.setEnabled(app, false, current?.api)
        current?.api?.forgetSession()
        close()
        pendingCameraId = null
        needsPassword = false
        errorMessage = null
        RingApi.saveAddress(app, null)
    }

    private fun close() {
        expiryWatch?.cancel()
        library?.close()
        library = null
        presentation = null
    }

    /** From an alert's tap: opens that camera's live view once the cameras are known. */
    fun openCameraFromAlert(cameraId: String) {
        pendingCameraId = cameraId
    }

    private fun openPendingCamera() {
        val id = pendingCameraId ?: return
        val current = library ?: return
        if (!current.loadedCameras) return
        val camera = current.cameras.firstOrNull { it.deviceId.equals(id, ignoreCase = true) || it.id == id }
        if (camera != null) {
            presentation = Presentation.Live(camera)
        } else {
            presentation = null
            // Try again when the camera list can be read.
            if (current.cameraError != null) return
        }
        pendingCameraId = null
    }

    override fun onCleared() {
        library?.close()
    }
}
