package io.github.ginettereno.ringoff.home

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material.icons.filled.PhotoCamera
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.github.ginettereno.ringoff.model.CameraStatus
import io.github.ginettereno.ringoff.model.RingCamera
import io.github.ginettereno.ringoff.ui.CameraStatusOverlay
import io.github.ginettereno.ringoff.ui.Formats
import io.github.ginettereno.ringoff.ui.RingOffIcons
import io.github.ginettereno.ringoff.ui.rememberNow
import io.github.ginettereno.ringoff.ui.spokenReadings
import java.time.Instant

private val PreviewBackground = Color(0xFF20263A)

/** A camera's newest picture with its readings, its source and age, and its name. */
@Composable
fun CameraCard(camera: RingCamera, picture: CameraPicture?, status: CameraStatus?, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val now by rememberNow()
    val spoken = listOf(spokenReadings(status, now), spokenAge(picture, now)).filter { it.isNotEmpty() }.joinToString(", ")
    Column(
        modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 14.dp)
            .clearAndSetSemantics {
                contentDescription = "Watch ${camera.name} live"
                if (spoken.isNotEmpty()) stateDescription = spoken
                role = Role.Button
                onClick { onClick(); true }
            },
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Box(
            Modifier
                .fillMaxWidth()
                .aspectRatio(16f / 9f)
                .clip(RoundedCornerShape(16.dp))
                .background(PreviewBackground),
        ) {
            if (picture != null) {
                val image = remember(picture.image) { picture.image.asImageBitmap() }
                Image(image, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
            } else {
                Icon(
                    RingOffIcons.Doorbell,
                    contentDescription = null,
                    tint = Color.White.copy(alpha = 0.6f),
                    modifier = Modifier.align(Alignment.Center).size(40.dp),
                )
            }
            CameraStatusOverlay(status, Modifier.align(Alignment.TopStart).padding(10.dp))
            if (picture != null) PictureAge(picture, now, Modifier.align(Alignment.BottomStart).padding(10.dp))
            Box(
                Modifier
                    .align(Alignment.BottomEnd)
                    .padding(10.dp)
                    .size(40.dp)
                    .background(Color.Black.copy(alpha = 0.6f), CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.Filled.PlayArrow, contentDescription = null, tint = Color.White)
            }
        }
        Text(camera.name, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
    }
}

/** Where the preview came from and how old it is, so an old picture never passes for the view at the door. */
@Composable
private fun PictureAge(picture: CameraPicture, now: Instant, modifier: Modifier = Modifier) {
    Row(
        modifier
            .background(Color.Black.copy(alpha = 0.82f), RoundedCornerShape(9.dp))
            .padding(horizontal = 9.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Icon(icon(picture.source), contentDescription = null, tint = Color.White, modifier = Modifier.size(16.dp))
        Text(
            label(picture.source) + " · " + (picture.taken?.let { Formats.age(it, now) } ?: "time unknown"),
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.SemiBold,
            color = Color.White,
        )
    }
}

private fun icon(source: CameraPicture.Source): ImageVector = when (source) {
    CameraPicture.Source.Snapshot -> Icons.Filled.PhotoCamera
    CameraPicture.Source.MotionClip, CameraPicture.Source.DingClip -> Icons.Filled.Movie
    CameraPicture.Source.LiveView -> Icons.Filled.Videocam
}

private fun label(source: CameraPicture.Source): String = when (source) {
    CameraPicture.Source.Snapshot -> "Snapshot"
    CameraPicture.Source.MotionClip -> "Motion clip"
    CameraPicture.Source.DingClip -> "Doorbell clip"
    CameraPicture.Source.LiveView -> "Live view"
}

private fun spokenAge(picture: CameraPicture?, now: Instant): String {
    picture ?: return ""
    val whenTaken = picture.taken?.let { Formats.age(it, now, wide = true) } ?: "at an unknown time"
    return "picture from " + label(picture.source).lowercase() + ", " + whenTaken
}
