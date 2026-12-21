package io.github.ginettereno.ringoff.clips

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import io.github.ginettereno.ringoff.home.CameraLibrary
import io.github.ginettereno.ringoff.model.RingRecording
import java.text.NumberFormat

/**
 * Starts saving a clip. On Android 8 and 9 it first asks for storage access, so a
 * refusal doesn't cost a download.
 */
@Composable
fun rememberClipSave(library: CameraLibrary): (RingRecording) -> Unit {
    val context = LocalContext.current
    var waiting by remember { mutableStateOf<RingRecording?>(null) }
    val start = { clip: RingRecording -> library.saver.save(clip, library.api) { library.refreshRecordings() } }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        val clip = waiting ?: return@rememberLauncherForActivityResult
        waiting = null
        if (granted) start(clip) else library.saver.storageDenied()
    }
    return { clip ->
        val allowed = !ClipSaver.needsStoragePermission || ContextCompat.checkSelfPermission(
            context, Manifest.permission.WRITE_EXTERNAL_STORAGE,
        ) == PackageManager.PERMISSION_GRANTED
        if (allowed) {
            start(clip)
        } else if (!library.saver.busy) {
            waiting = clip
            ask.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
        }
    }
}

/** The download progress, the confirmation and the failure dialog. */
@Composable
fun SaveStatus(saver: ClipSaver, modifier: Modifier = Modifier) {
    val phase = saver.phase
    var shown by remember { mutableStateOf(phase) }
    if (phase != null) shown = phase
    AnimatedVisibility(
        visible = phase != null,
        modifier = modifier,
        enter = slideInVertically { it } + fadeIn(),
        exit = slideOutVertically { it } + fadeOut(),
    ) {
        Surface(
            shape = CircleShape,
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            shadowElevation = 6.dp,
            modifier = Modifier.semantics(mergeDescendants = false) { liveRegion = LiveRegionMode.Polite },
        ) {
            Row(
                Modifier.padding(start = 16.dp, end = 8.dp, top = 6.dp, bottom = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                when (val current = shown) {
                    is ClipSaver.Phase.Downloading -> {
                        val fraction = current.fraction
                        if (fraction == null) {
                            CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                            Text("Downloading clip…", style = MaterialTheme.typography.labelLarge)
                        } else {
                            CircularProgressIndicator(progress = { fraction }, modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                            Text(
                                "Downloading clip… " + NumberFormat.getPercentInstance().format(fraction.toDouble()),
                                style = MaterialTheme.typography.labelLarge.copy(fontFeatureSettings = "tnum"),
                            )
                        }
                        TextButton(onClick = saver::cancel) { Text("Cancel") }
                    }
                    ClipSaver.Phase.Saved -> {
                        Icon(Icons.Filled.CheckCircle, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                        Text(
                            "Saved to Movies › ${ClipSaver.FOLDER}",
                            style = MaterialTheme.typography.labelLarge,
                            modifier = Modifier.padding(end = 8.dp, top = 10.dp, bottom = 10.dp),
                        )
                    }
                    null -> Unit
                }
            }
        }
    }

    val failure = saver.failure ?: return
    val context = LocalContext.current
    AlertDialog(
        onDismissRequest = { saver.failure = null },
        title = { Text("Couldn’t save the clip") },
        text = { Text(failure.message) },
        confirmButton = {
            if (failure.offersSettings) {
                TextButton(onClick = {
                    saver.failure = null
                    context.startActivity(
                        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null)),
                    )
                }) { Text("Open Settings") }
            } else {
                TextButton(onClick = { saver.failure = null }) { Text("OK") }
            }
        },
        dismissButton = if (failure.offersSettings) {
            { TextButton(onClick = { saver.failure = null }) { Text("OK") } }
        } else {
            null
        },
    )
}
