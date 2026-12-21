package io.github.ginettereno.ringoff.clips

import androidx.activity.compose.BackHandler
import androidx.annotation.OptIn
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.PlayerView
import io.github.ginettereno.ringoff.home.CameraLibrary
import io.github.ginettereno.ringoff.home.ConfirmDelete
import io.github.ginettereno.ringoff.model.RingRecording
import io.github.ginettereno.ringoff.ui.DarkSystemBars
import io.github.ginettereno.ringoff.ui.Notice
import io.github.ginettereno.ringoff.ui.theme.RingOffTheme
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

/** A recorded clip with sound, Save and Delete. */
@OptIn(UnstableApi::class)
@kotlin.OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ClipPlayerScreen(clip: RingRecording, library: CameraLibrary, onClose: () -> Unit) {
    BackHandler(onBack = onClose)
    DarkSystemBars()
    val context = LocalContext.current
    val save = rememberClipSave(library)
    var attempt by remember { mutableIntStateOf(0) }
    var failure by remember { mutableStateOf<String?>(null) }
    var confirmingDelete by remember { mutableStateOf(false) }

    val player = remember(attempt) {
        // The app's client carries the session cookie and keeps redirects on this server.
        val sources = DefaultMediaSourceFactory(OkHttpDataSource.Factory(library.api.client))
        ExoPlayer.Builder(context).setMediaSourceFactory(sources).build().apply {
            setAudioAttributes(
                AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(),
                true,
            )
            setMediaItem(MediaItem.fromUri(library.api.recordingUrl(clip).toString()))
            prepare()
            playWhenReady = true
        }
    }
    DisposableEffect(player) {
        val listener = object : Player.Listener {
            override fun onPlayerError(error: PlaybackException) {
                val status = (error.cause as? HttpDataSource.InvalidResponseCodeException)?.responseCode
                if (status == 401) library.api.reportSessionExpired()
                failure = when {
                    status == 404 -> "This clip is no longer on your Ring Off server."
                    error.cause is HttpDataSource.HttpDataSourceException -> "The clip couldn’t be loaded from your Ring Off server."
                    else -> "This clip can’t be played. It may be damaged or still being recorded."
                }
            }
        }
        player.addListener(listener)
        onDispose {
            player.removeListener(listener)
            player.release()
        }
    }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { player.pause() }

    RingOffTheme(dark = true) {
        Scaffold(
            containerColor = Color.Black,
            contentColor = Color.White,
            topBar = {
                TopAppBar(
                    title = { Text(clip.eventTitle) },
                    navigationIcon = {
                        IconButton(onClick = onClose) { Icon(Icons.Filled.Close, contentDescription = "Close recording") }
                    },
                    actions = {
                        IconButton(onClick = { save(clip) }, enabled = !library.saver.busy) {
                            Icon(Icons.Filled.Download, contentDescription = "Save to phone")
                        }
                        IconButton(onClick = { confirmingDelete = true }) {
                            Icon(Icons.Filled.Delete, contentDescription = "Delete clip")
                        }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Black),
                )
            },
        ) { padding ->
            Column(Modifier.fillMaxSize().padding(padding)) {
                Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                    val message = failure
                    if (message != null) {
                        Notice("Clip unavailable", Icons.Filled.Movie, message) {
                            failure = null
                            attempt++
                        }
                    } else {
                        AndroidView(
                            factory = { PlayerView(it).apply { setShowNextButton(false); setShowPreviousButton(false) } },
                            update = { it.player = player },
                            onRelease = { it.player = null },
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                }
                Column(Modifier.fillMaxWidth().padding(16.dp)) {
                    Text(library.name(clip.deviceId), style = MaterialTheme.typography.titleMedium, color = Color.White)
                    Text(
                        clip.created.atZone(ZoneId.systemDefault()).format(DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM)),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            // Under the top bar, clear of the player's controls.
            Box(Modifier.fillMaxSize().padding(padding).padding(top = 8.dp), contentAlignment = Alignment.TopCenter) {
                SaveStatus(library.saver)
            }
        }
        if (confirmingDelete) {
            ConfirmDelete(
                title = "Delete this clip?",
                message = "It is removed from your Ring Off server. This can’t be undone.",
                action = "Delete clip",
                onConfirm = {
                    player.pause()
                    library.delete(listOf(clip))
                    onClose()
                },
                onDismiss = { confirmingDelete = false },
            )
        }
    }
}
