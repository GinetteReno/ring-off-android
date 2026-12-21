package io.github.ginettereno.ringoff.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Battery0Bar
import androidx.compose.material.icons.filled.Battery2Bar
import androidx.compose.material.icons.filled.Battery4Bar
import androidx.compose.material.icons.filled.Battery6Bar
import androidx.compose.material.icons.filled.BatteryFull
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.github.ginettereno.ringoff.model.CameraStatus
import java.text.NumberFormat
import java.time.Instant
import kotlin.math.abs

/**
 * Battery, Wi-Fi and when the camera last reported them, for a corner of a camera
 * picture. Shows nothing when there are no readings.
 */
@Composable
fun CameraStatusOverlay(status: CameraStatus?, modifier: Modifier = Modifier) {
    if (status == null || !status.hasReadings) return
    val now by rememberNow()
    val spoken = spokenReadings(status, now)
    Column(
        modifier
            .background(Color.Black.copy(alpha = 0.82f), RoundedCornerShape(9.dp))
            .padding(horizontal = 9.dp, vertical = 6.dp)
            .clearAndSetSemantics { contentDescription = spoken },
        verticalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            status.batteryPercent?.let { percent ->
                Reading(batteryIcon(percent), NumberFormat.getPercentInstance().format(percent / 100.0))
            }
            status.wifiDbm?.let { Reading(Icons.Filled.Wifi, "$it dBm") }
        }
        status.updated?.let { updated ->
            // A battery doorbell reports only when it wakes.
            Text(
                "Updated " + Formats.age(updated, now),
                style = MaterialTheme.typography.labelSmall,
                color = Color.White.copy(alpha = 0.75f),
            )
        }
    }
}

@Composable
private fun Reading(icon: ImageVector, text: String) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        Icon(icon, contentDescription = null, tint = Color.White, modifier = Modifier.size(16.dp))
        Text(
            text,
            style = MaterialTheme.typography.labelLarge.copy(fontFeatureSettings = "tnum"),
            fontWeight = FontWeight.SemiBold,
            color = Color.White,
        )
    }
}

private fun batteryIcon(percent: Int): ImageVector = when {
    percent < 13 -> Icons.Filled.Battery0Bar
    percent < 38 -> Icons.Filled.Battery2Bar
    percent < 63 -> Icons.Filled.Battery4Bar
    percent < 88 -> Icons.Filled.Battery6Bar
    else -> Icons.Filled.BatteryFull
}

/** "Battery 61 percent, Wi-Fi signal minus 60 decibels relative to one milliwatt, updated 5 minutes ago". */
fun spokenReadings(status: CameraStatus?, now: Instant = Instant.now()): String {
    val readings = mutableListOf<String>()
    status?.batteryPercent?.let { readings += "Battery $it percent" }
    status?.wifiDbm?.let { readings += "Wi-Fi signal " + (if (it < 0) "minus ${abs(it)}" else "$it") + " decibels relative to one milliwatt" }
    if (readings.isNotEmpty()) status?.updated?.let { readings += "updated " + Formats.age(it, now, wide = true) }
    return readings.joinToString(", ")
}
