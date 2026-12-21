package io.github.ginettereno.ringoff

import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.rememberTopAppBarState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import io.github.ginettereno.ringoff.clips.ClipPlayerScreen
import io.github.ginettereno.ringoff.connect.ConnectScreen
import io.github.ginettereno.ringoff.connect.ConnectingScreen
import io.github.ginettereno.ringoff.home.CameraLibrary
import io.github.ginettereno.ringoff.home.EventFilter
import io.github.ginettereno.ringoff.home.HomeScreen
import io.github.ginettereno.ringoff.live.LiveScreen
import io.github.ginettereno.ringoff.settings.SettingsScreen
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch

@Composable
fun RingOffApp(model: AppModel) {
    val library = model.library
    when {
        library != null -> key(library) { SessionScreens(model, library) }
        model.restoring -> ConnectingScreen()
        else -> ConnectScreen(model)
    }
}

/** The home screen and what can cover it, for one signed-in server. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SessionScreens(model: AppModel, library: CameraLibrary) {
    val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    val active = lifecycle.isAtLeast(Lifecycle.State.STARTED)
    val presentation = model.presentation
    val showingHome = active && presentation == null
    // Kept here so the list keeps its place while another screen covers it.
    val listState = rememberLazyListState()
    val topBarState = rememberTopAppBarState()
    var filter by rememberSaveable { mutableStateOf(EventFilter.All) }

    // Cameras and events refresh when the app comes to the front.
    LaunchedEffect(active) {
        if (!active) {
            library.pauseCameraStatuses()
            library.pausePictures()
            return@LaunchedEffect
        }
        coroutineScope {
            launch { library.refreshCameraList() }
            launch { library.refreshRecordingSettings() }
            library.refreshRecordings()
        }
    }
    // The home screen and the live view share the readings schedule.
    val showsReadings = active && (presentation == null || presentation is Presentation.Live)
    LaunchedEffect(showsReadings) {
        if (showsReadings) library.monitorCameraStatuses()
    }
    // Restarts when the camera list changes so new cameras get a picture at once.
    LaunchedEffect(showingHome, library.cameras) {
        if (showingHome) library.monitorPictures()
    }

    when (presentation) {
        null -> HomeScreen(library, listState, topBarState, filter, { filter = it }, onOpen = { model.presentation = it })
        Presentation.Settings -> SettingsScreen(model, library, onClose = { model.presentation = null })
        is Presentation.Clip -> ClipPlayerScreen(presentation.recording, library, onClose = { model.presentation = null })
        is Presentation.Live -> LiveScreen(
            camera = presentation.camera,
            api = library.api,
            status = library.status(presentation.camera),
            onFrame = { library.rememberLiveFrame(it, presentation.camera) },
            onSignInRequired = { model.requireLogin(library) },
            onClose = { model.presentation = null },
        )
    }
}
