package io.github.ginettereno.ringoff.live

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.net.Uri
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import android.view.SurfaceView
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.CallEnd
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import io.github.ginettereno.ringoff.model.CameraStatus
import io.github.ginettereno.ringoff.model.RingCamera
import io.github.ginettereno.ringoff.net.RingApi
import io.github.ginettereno.ringoff.talk.IntercomCall
import io.github.ginettereno.ringoff.ui.CameraStatusOverlay
import io.github.ginettereno.ringoff.ui.DarkSystemBars

private const val TAG = "RingOffLive"

/**
 * A camera's live picture, full screen, with sound and Talk. go2rtc's stream plays
 * while it works; after its first failure the view shows Ring Off's MJPEG feed for
 * as long as it stays open. Nothing streams while the app is in the background, so
 * the doorbell can sleep.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LiveScreen(
    camera: RingCamera,
    api: RingApi,
    status: CameraStatus?,
    onFrame: (Bitmap) -> Unit,
    onSignInRequired: () -> Unit,
    onClose: () -> Unit,
) {
    val context = LocalContext.current
    val lifecycleState by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    val foreground = lifecycleState.isAtLeast(Lifecycle.State.STARTED)
    val socketRequest = remember(camera, api) { api.liveSocketRequest(camera) }
    var useMjpeg by remember(camera) { mutableStateOf(socketRequest == null) }
    var attempt by remember { mutableIntStateOf(0) }
    var failure by remember { mutableStateOf<String?>(null) }
    var playing by remember { mutableStateOf(false) }
    var hasSound by remember { mutableStateOf(false) }
    var frame by remember { mutableStateOf<Bitmap?>(null) }
    var aspect by remember { mutableFloatStateOf(1f) }
    var soundOn by remember { mutableStateOf(LiveSound.isOn(context)) }
    var player by remember { mutableStateOf<LivePlayer?>(null) }
    val surface = remember { SurfaceView(context) }
    val call = remember { IntercomCall(context) }
    val onFrameNow by rememberUpdatedState(onFrame)
    val onSignInNow by rememberUpdatedState(onSignInRequired)
    val audible = soundOn && !call.phase.inCall

    DarkSystemBars()
    BackHandler {
        call.end()
        onClose()
    }
    DisposableEffect(Unit) { onDispose { call.end() } }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { call.end() }
    LaunchedEffect(player, audible) { player?.setAudible(audible) }

    LaunchedEffect(foreground, useMjpeg, attempt) {
        failure = null
        playing = false
        frame = null
        if (!foreground) return@LaunchedEffect
        if (!useMjpeg && socketRequest != null) {
            val live = LivePlayer(context, api.client, socketRequest)
            live.setAudible(audible)
            player = live
            try {
                live.run(surface) { event ->
                    when (event) {
                        LiveEvent.Playing -> playing = true
                        is LiveEvent.Sound -> hasSound = event.available
                        is LiveEvent.Size -> aspect = event.width.toFloat() / event.height
                        is LiveEvent.Frame -> onFrameNow(event.bitmap)
                    }
                }
            } catch (e: LiveEnd.SignInRequired) {
                hasSound = false
                call.end()
                onSignInNow()
                failure = MjpegException.Reason.SignInRequired.message
            } catch (e: LiveEnd.Fallback) {
                Log.i(TAG, "Live stream fell back to MJPEG: ${e.message}")
                hasSound = false
                useMjpeg = true
            } finally {
                player = null
            }
            return@LaunchedEffect
        }
        hasSound = false
        var lastPreview = 0L
        try {
            playMjpeg(api.client, api.mjpegRequest(camera)) { image ->
                frame = image
                val now = SystemClock.elapsedRealtime()
                if (now - lastPreview > 3_000) {
                    lastPreview = now
                    onFrameNow(image)
                }
            }
        } catch (e: MjpegException) {
            frame = null
            if (e.reason == MjpegException.Reason.SignInRequired) {
                call.end()
                onSignInNow()
            }
            failure = e.message
        } catch (e: java.io.IOException) {
            frame = null
            failure = MjpegException.Reason.Unavailable.message
        }
    }

    MaterialTheme(colorScheme = darkColorScheme()) {
        Scaffold(
            containerColor = Color.Black,
            contentColor = Color.White,
            topBar = {
                TopAppBar(
                    title = { Text(camera.name, maxLines = 1) },
                    navigationIcon = {
                        IconButton(onClick = {
                            call.end()
                            onClose()
                        }) { Icon(Icons.Filled.Close, contentDescription = "Close live view") }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Black),
                )
            },
            bottomBar = { TalkControls(call, camera, api) },
        ) { padding ->
            Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.Center) {
                val message = failure
                when {
                    message != null -> Column(
                        Modifier.padding(16.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Text(message, textAlign = TextAlign.Center)
                        FilledTonalButton(onClick = { attempt++ }) { Text("Try again") }
                    }
                    !useMjpeg -> {
                        AndroidView(factory = { surface }, modifier = Modifier.aspectRatio(aspect))
                        if (!playing) Connecting()
                    }
                    frame != null -> Image(
                        frame!!.asImageBitmap(),
                        contentDescription = "Live camera video",
                        contentScale = ContentScale.Fit,
                        modifier = Modifier.fillMaxSize(),
                    )
                    else -> Connecting()
                }
                CameraStatusOverlay(status, Modifier.align(Alignment.TopStart).padding(10.dp))
                if (hasSound) {
                    val inCall = call.phase.inCall
                    IconButton(
                        onClick = {
                            soundOn = !soundOn
                            LiveSound.set(context, soundOn)
                        },
                        enabled = !inCall,
                        colors = IconButtonDefaults.iconButtonColors(
                            containerColor = Color.Black.copy(alpha = 0.55f),
                            contentColor = Color.White,
                            disabledContainerColor = Color.Black.copy(alpha = 0.55f),
                            disabledContentColor = Color.White.copy(alpha = 0.5f),
                        ),
                        modifier = Modifier.align(Alignment.TopEnd).padding(10.dp).size(40.dp),
                    ) {
                        Icon(
                            if (audible) Icons.AutoMirrored.Filled.VolumeUp else Icons.AutoMirrored.Filled.VolumeOff,
                            contentDescription = if (soundOn) "Mute live sound" else "Play live sound",
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun Connecting() {
    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
        CircularProgressIndicator(color = Color.White)
        Text("Connecting to camera…")
    }
}

@Composable
private fun TalkControls(call: IntercomCall, camera: RingCamera, api: RingApi) {
    val context = LocalContext.current
    val microphone = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) call.start(api, camera) else call.denied()
    }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        if (hasMicrophone(context)) call.permissionGranted()
    }
    val phase = call.phase
    Column(
        Modifier.fillMaxWidth().background(Color.Black).navigationBarsPadding().padding(16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        when (phase) {
            IntercomCall.Phase.Idle -> if (camera.deviceId == null) Text("Talk is unavailable for this camera.")
            IntercomCall.Phase.Permission -> Text("Waiting for microphone access…")
            IntercomCall.Phase.Connecting -> Text("Connecting to the doorbell…")
            IntercomCall.Phase.Talking -> Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Filled.GraphicEq, contentDescription = null)
                Spacer(Modifier.width(8.dp))
                Text("Talking")
            }
            IntercomCall.Phase.Denied -> {
                Text("Allow microphone access for Ring Off in Android settings.", textAlign = TextAlign.Center)
                FilledTonalButton(onClick = { openAppSettings(context) }) { Text("Open settings") }
            }
            is IntercomCall.Phase.Failed -> Text(phase.message, textAlign = TextAlign.Center)
        }
        if (phase.inCall) {
            Button(
                onClick = { call.end() },
                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFD32F2F), contentColor = Color.White),
                modifier = Modifier.widthIn(min = 140.dp),
            ) {
                Icon(Icons.Filled.CallEnd, contentDescription = null)
                Spacer(Modifier.width(8.dp))
                Text("End call")
            }
        } else if (camera.deviceId != null && phase != IntercomCall.Phase.Denied) {
            Button(
                onClick = {
                    if (hasMicrophone(context)) {
                        call.start(api, camera)
                    } else {
                        call.awaitPermission()
                        microphone.launch(Manifest.permission.RECORD_AUDIO)
                    }
                },
                modifier = Modifier.widthIn(min = 140.dp),
            ) {
                Icon(Icons.Filled.Mic, contentDescription = null)
                Spacer(Modifier.width(8.dp))
                Text("Talk")
            }
        }
    }
}

private fun hasMicrophone(context: Context) =
    ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

private fun openAppSettings(context: Context) {
    context.startActivity(
        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    )
}

/** The speaker button's setting, remembered across live views. Sound is on until turned off. */
private object LiveSound {
    private const val FILE = "live"
    private const val KEY = "sound_on"

    fun isOn(context: Context) = context.getSharedPreferences(FILE, Context.MODE_PRIVATE).getBoolean(KEY, true)

    fun set(context: Context, on: Boolean) =
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit { putBoolean(KEY, on) }
}
