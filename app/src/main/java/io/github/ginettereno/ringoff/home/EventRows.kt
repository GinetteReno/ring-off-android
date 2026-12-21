package io.github.ginettereno.ringoff.home

import android.text.format.DateFormat
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.DirectionsWalk
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.PlayCircleOutline
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.Text
import androidx.compose.material3.rememberSwipeToDismissBoxState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.DpOffset
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.github.ginettereno.ringoff.model.RingRecording
import io.github.ginettereno.ringoff.ui.Formats
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Date

enum class EventFilter(val label: String, val kind: String?) {
    All("All", null),
    Doorbell("Doorbell", "ding"),
    Motion("Motion", "motion");

    fun includes(clip: RingRecording) = kind == null || clip.kind == kind
}

/** The heading, the filter and the storage summary above the clips. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EventsHeader(
    recordings: List<RingRecording>,
    retentionDays: Int?,
    filter: EventFilter,
    onFilterChange: (EventFilter) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 20.dp, bottom = 4.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(
            "Events",
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.semantics { heading() },
        )
        if (recordings.isEmpty()) return@Column
        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
            EventFilter.entries.forEachIndexed { index, option ->
                SegmentedButton(
                    selected = option == filter,
                    onClick = { onFilterChange(option) },
                    shape = SegmentedButtonDefaults.itemShape(index, EventFilter.entries.size),
                ) { Text(option.label) }
            }
        }
        // The whole list, whatever the filter shows, and how long Ring Off keeps it.
        Column(Modifier.semantics(mergeDescendants = true) {}) {
            val bytes = recordings.sumOf { it.size.coerceAtLeast(0) }
            Text(
                Formats.count(recordings.size, "clip") + " · " + Formats.bytes(bytes) + " on your Ring Off server",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (retentionDays != null) {
                Text(
                    if (retentionDays > 0) "Clips older than ${Formats.count(retentionDays, "day")} are removed automatically."
                    else "Ring Off keeps clips until you delete them.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
fun DeletionProgressRow(progress: DeletionProgress, modifier: Modifier = Modifier) {
    Column(modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Deleting ${progress.done} of ${progress.total} clips…", style = MaterialTheme.typography.bodyMedium)
        LinearProgressIndicator(
            progress = { progress.done.toFloat() / progress.total.coerceAtLeast(1) },
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@Composable
fun DayHeader(day: LocalDate, modifier: Modifier = Modifier) {
    val today = LocalDate.now()
    val label = when (day) {
        today -> "Today"
        today.minusDays(1) -> "Yesterday"
        else -> day.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM))
    }
    Text(
        label,
        style = MaterialTheme.typography.titleSmall,
        fontWeight = FontWeight.SemiBold,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surface)
            .padding(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 6.dp)
            .semantics { heading() },
    )
}

/**
 * One recorded event. Tap to play; swipe to delete; press and hold for Save and Delete.
 * In select mode a tap ticks it instead.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun ClipRow(
    clip: RingRecording,
    cameraName: String,
    selecting: Boolean,
    selected: Boolean,
    canSave: Boolean,
    onPlay: () -> Unit,
    onToggle: () -> Unit,
    onSave: () -> Unit,
    onDelete: () -> Unit,
    modifier: Modifier = Modifier,
) {
    if (selecting) {
        ClipRowContent(
            clip, cameraName,
            modifier.toggleable(selected, role = Role.Checkbox) { onToggle() },
        ) { Checkbox(checked = selected, onCheckedChange = null) }
        return
    }
    val haptics = LocalHapticFeedback.current
    var menu by remember { mutableStateOf(false) }
    var pressedAt by remember { mutableStateOf(Offset.Zero) }
    var rowHeight by remember { mutableIntStateOf(0) }
    val density = LocalDensity.current
    val swipe = rememberSwipeToDismissBoxState(
        confirmValueChange = { value ->
            if (value == SwipeToDismissBoxValue.EndToStart) onDelete()
            value == SwipeToDismissBoxValue.EndToStart
        },
        // Well past a sideways nudge while scrolling.
        positionalThreshold = { distance -> distance * 0.4f },
    )
    SwipeToDismissBox(
        state = swipe,
        enableDismissFromStartToEnd = false,
        modifier = modifier,
        backgroundContent = {
            Box(
                Modifier.fillMaxSize().background(MaterialTheme.colorScheme.error).padding(horizontal = 24.dp),
                contentAlignment = Alignment.CenterEnd,
            ) {
                Icon(Icons.Filled.Delete, contentDescription = null, tint = MaterialTheme.colorScheme.onError)
            }
        },
    ) {
        Box(
            Modifier
                .onSizeChanged { rowHeight = it.height }
                .pointerInput(Unit) {
                    // Remember where the finger went down so the menu opens there.
                    awaitEachGesture { pressedAt = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial).position }
                },
        ) {
            ClipRowContent(
                clip, cameraName,
                Modifier
                    .background(MaterialTheme.colorScheme.surface)
                    .combinedClickable(
                        onClickLabel = "Play recording",
                        onLongClickLabel = "Show clip actions",
                        onLongClick = {
                            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                            menu = true
                        },
                        onClick = onPlay,
                    )
                    .semantics {
                        // TalkBack does not offer the swipe on its own.
                        customActions = listOf(
                            CustomAccessibilityAction("Delete") { onDelete(); true },
                            CustomAccessibilityAction("Save to phone") { if (canSave) onSave(); canSave },
                        )
                    },
            ) {
                Icon(Icons.Filled.PlayCircleOutline, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            DropdownMenu(
                expanded = menu,
                onDismissRequest = { menu = false },
                offset = with(density) { DpOffset(pressedAt.x.toDp(), (pressedAt.y - rowHeight).toDp()) },
            ) {
                DropdownMenuItem(
                    text = { Text("Save to phone") },
                    leadingIcon = { Icon(Icons.Filled.Download, contentDescription = null) },
                    enabled = canSave,
                    onClick = {
                        menu = false
                        onSave()
                    },
                )
                DropdownMenuItem(
                    text = { Text("Delete", color = MaterialTheme.colorScheme.error) },
                    leadingIcon = { Icon(Icons.Filled.Delete, contentDescription = null, tint = MaterialTheme.colorScheme.error) },
                    onClick = {
                        menu = false
                        onDelete()
                    },
                )
            }
        }
    }
}

@Composable
private fun ClipRowContent(clip: RingRecording, cameraName: String, modifier: Modifier, trailing: @Composable () -> Unit) {
    val context = LocalContext.current
    val time = remember(clip.created) { DateFormat.getTimeFormat(context).format(Date.from(clip.created)) }
    Row(
        modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Box(
            Modifier.size(42.dp).background(MaterialTheme.colorScheme.surfaceContainerHighest, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                if (clip.isDoorbell) Icons.Filled.Notifications else Icons.AutoMirrored.Filled.DirectionsWalk,
                contentDescription = null,
                tint = if (clip.isDoorbell) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(22.dp),
            )
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(clip.eventTitle, style = MaterialTheme.typography.titleMedium)
            Text(cameraName, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(time, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(
                Formats.bytes(clip.size),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.75f),
            )
        }
        trailing()
    }
}
