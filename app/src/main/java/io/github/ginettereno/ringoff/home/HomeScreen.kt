package io.github.ginettereno.ringoff.home

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material.icons.filled.WifiOff
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LargeTopAppBar
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.TopAppBarState
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.rememberTopAppBarState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.dp
import io.github.ginettereno.ringoff.Presentation
import io.github.ginettereno.ringoff.clips.SaveStatus
import io.github.ginettereno.ringoff.clips.rememberClipSave
import io.github.ginettereno.ringoff.ui.Formats
import io.github.ginettereno.ringoff.ui.InlineError
import io.github.ginettereno.ringoff.ui.LoadingRow
import io.github.ginettereno.ringoff.ui.Notice
import java.time.ZoneId
import kotlinx.coroutines.launch

private val ContentWidth = 640.dp
private val selectionSaver = listSaver<Set<String>, String>({ it.toList() }, { it.toSet() })

/** One screen: the camera previews, then the recorded events in the same list. */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun HomeScreen(
    library: CameraLibrary,
    listState: LazyListState,
    topBarState: TopAppBarState,
    filter: EventFilter,
    onFilterChange: (EventFilter) -> Unit,
    onOpen: (Presentation) -> Unit,
) {
    val scope = rememberCoroutineScope()
    val save = rememberClipSave(library)
    var selecting by rememberSaveable { mutableStateOf(false) }
    var selection by rememberSaveable(stateSaver = selectionSaver) { mutableStateOf(emptySet<String>()) }
    var confirmingSelected by remember { mutableStateOf(false) }
    var confirmingAll by remember { mutableStateOf(false) }
    var refreshing by remember { mutableStateOf(false) }
    val recordings = library.recordings
    // The clips the filter shows, which is what Delete all removes.
    val shown = remember(recordings, filter) { recordings.filter(filter::includes) }
    val days = remember(shown) { shown.groupBy { it.created.atZone(ZoneId.systemDefault()).toLocalDate() } }

    fun setSelecting(on: Boolean) {
        selection = emptySet()
        selecting = on
    }
    LaunchedEffect(shown) {
        selection = selection intersect shown.mapTo(HashSet()) { it.id }
        if (recordings.isEmpty()) setSelecting(false)
    }
    BackHandler(enabled = selecting) { setSelecting(false) }

    // A phone on its side has no room for the large title or a full-width preview.
    val screenHeight = with(LocalDensity.current) { LocalWindowInfo.current.containerSize.height.toDp() }
    val shortScreen = screenHeight < 480.dp
    val previewWidth = if (shortScreen) screenHeight * (0.62f * 16f / 9f) else ContentWidth
    // Its own state: the large bar's collapse offset would make the small bar's height negative.
    val pinnedState = rememberTopAppBarState()
    val scrollBehavior = if (shortScreen) {
        TopAppBarDefaults.pinnedScrollBehavior(pinnedState)
    } else {
        TopAppBarDefaults.exitUntilCollapsedScrollBehavior(topBarState)
    }
    // One spinner for the whole screen until either half has loaded.
    val loading = !library.loadedCameras && !library.loadedRecordings

    Scaffold(
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        topBar = {
            if (selecting) {
                TopAppBar(
                    title = { Text(if (selection.isEmpty()) "Select clips" else "${selection.size} selected") },
                    navigationIcon = {
                        IconButton(onClick = { setSelecting(false) }) { Icon(Icons.Filled.Close, contentDescription = "Done") }
                    },
                )
            } else {
                val actions: @Composable RowScope.() -> Unit = {
                        IconButton(onClick = { onOpen(Presentation.Settings) }) {
                            Icon(Icons.Outlined.Settings, contentDescription = "Settings")
                        }
                        if (recordings.isNotEmpty()) {
                            ClipMenu(
                                filter = filter,
                                hasShown = shown.isNotEmpty(),
                                deleting = library.deletionProgress != null,
                                onSelect = { setSelecting(true) },
                                onDeleteAll = { confirmingAll = true },
                            )
                        }
                }
                if (shortScreen) {
                    TopAppBar(title = { Text("Ring Off") }, actions = actions, scrollBehavior = scrollBehavior)
                } else {
                    LargeTopAppBar(title = { Text("Ring Off") }, actions = actions, scrollBehavior = scrollBehavior)
                }
            }
        },
        bottomBar = {
            if (selecting) {
                Surface(tonalElevation = 3.dp) {
                    Box(Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 16.dp, vertical = 12.dp), contentAlignment = Alignment.Center) {
                        Button(
                            onClick = { confirmingSelected = true },
                            enabled = selection.isNotEmpty(),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = MaterialTheme.colorScheme.error,
                                contentColor = MaterialTheme.colorScheme.onError,
                            ),
                            modifier = Modifier.widthIn(max = ContentWidth).fillMaxWidth(),
                        ) {
                            Text(if (selection.isEmpty()) "Delete" else "Delete " + Formats.count(selection.size, "clip"))
                        }
                    }
                }
            }
        },
    ) { padding ->
        PullToRefreshBox(
            isRefreshing = refreshing,
            onRefresh = {
                scope.launch {
                    refreshing = true
                    try {
                        library.refreshAll()
                    } finally {
                        refreshing = false
                    }
                }
            },
            modifier = Modifier.fillMaxSize().padding(top = padding.calculateTopPadding()),
        ) {
            if (loading) {
                Column(
                    Modifier.fillMaxSize(),
                    verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    CircularProgressIndicator()
                    Text("Loading…", color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                return@PullToRefreshBox
            }
            val row = Modifier.widthIn(max = ContentWidth).fillMaxWidth()
            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(bottom = padding.calculateBottomPadding() + 88.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                // Always the first item, so a message appearing above the previews is
                // not scrolled out of sight by the list keeping its place.
                item(key = "cameras-status") {
                    val cameraError = library.cameraError
                    when {
                        cameraError != null && library.cameras.isEmpty() ->
                            Notice("Cameras unavailable", Icons.Filled.WifiOff, cameraError, row) { scope.launch { library.refreshCameras() } }
                        cameraError != null -> InlineError(cameraError, row)
                        library.cameras.isEmpty() && library.loadedCameras ->
                            Notice("No cameras yet", Icons.Filled.Videocam, "Cameras appear here after Ring Off discovers them.", row) {
                                scope.launch { library.refreshCameras() }
                            }
                        library.cameras.isEmpty() -> LoadingRow("Loading cameras…", row)
                    }
                }
                // Keyed by position: a camera added above must not scroll the list away from the top.
                items(library.cameras.size, key = { "camera/$it" }) { index ->
                    val camera = library.cameras[index]
                    // Lined up with the events below, even when narrower than them.
                    Box(row) {
                        CameraCard(
                            camera = camera,
                            picture = library.picture(camera),
                            status = library.status(camera),
                            onClick = { onOpen(Presentation.Live(camera)) },
                            modifier = Modifier.widthIn(max = previewWidth).fillMaxWidth(),
                        )
                    }
                }

                item(key = "events") { EventsHeader(recordings, library.retentionDays, filter, onFilterChange, row) }
                library.deletionProgress?.let { progress -> item(key = "deleting") { DeletionProgressRow(progress, row) } }
                library.deletionError?.let { error -> item(key = "deletion-error") { InlineError(error, row) } }
                val recordingError = library.recordingError
                when {
                    recordingError != null && recordings.isEmpty() -> item(key = "events-notice") {
                        Notice("Events unavailable", Icons.Filled.WifiOff, recordingError, row) { scope.launch { library.refreshRecordings() } }
                    }
                    // The same failure is already said above the previews.
                    recordingError != null && recordingError == library.cameraError && library.cameras.isNotEmpty() -> Unit
                    recordingError != null -> item(key = "events-error") { InlineError(recordingError, row) }
                    recordings.isEmpty() && library.loadedRecordings -> item(key = "events-notice") {
                        Notice("No recorded events", Icons.Filled.History, "Doorbell and motion clips will appear here when Ring Off records them.", row)
                    }
                    recordings.isEmpty() -> item(key = "events-loading") { LoadingRow("Loading events…", row) }
                    shown.isEmpty() && library.deletionProgress == null -> item(key = "events-notice") {
                        Notice("No ${filter.label.lowercase()} clips", Icons.Filled.Movie, "Choose All to see other recorded events.", row)
                    }
                }
                for ((day, clips) in days) {
                    stickyHeader(key = "day/$day") { DayHeader(day, row) }
                    items(clips, key = { it.id }) { clip ->
                        ClipRow(
                            clip = clip,
                            cameraName = library.name(clip.deviceId),
                            selecting = selecting,
                            selected = clip.id in selection,
                            canSave = !library.saver.busy,
                            onPlay = { onOpen(Presentation.Clip(clip)) },
                            onToggle = { selection = if (clip.id in selection) selection - clip.id else selection + clip.id },
                            onSave = { save(clip) },
                            onDelete = { library.delete(listOf(clip)) },
                            modifier = row,
                        )
                    }
                }
            }
        }
        Box(Modifier.fillMaxSize().padding(padding).padding(bottom = 12.dp), contentAlignment = Alignment.BottomCenter) {
            SaveStatus(library.saver)
        }
    }

    if (confirmingSelected) {
        val count = selection.size
        ConfirmDelete(
            title = "Delete " + Formats.count(count, "clip") + "?",
            message = "They are removed from your Ring Off server. This can’t be undone.",
            action = "Delete " + Formats.count(count, "clip"),
            onConfirm = {
                library.delete(recordings.filter { it.id in selection })
                setSelecting(false)
            },
            onDismiss = { confirmingSelected = false },
        )
    }
    if (confirmingAll) {
        val count = shown.size
        ConfirmDelete(
            title = when (filter) {
                EventFilter.All -> if (count == 1) "Delete 1 clip?" else "Delete all $count clips?"
                EventFilter.Doorbell -> "Delete " + Formats.count(count, "doorbell clip") + "?"
                EventFilter.Motion -> "Delete " + Formats.count(count, "motion clip") + "?"
            },
            message = if (count == 1) "It is removed from your Ring Off server. This can’t be undone."
            else "They are removed from your Ring Off server. This can’t be undone.",
            action = "Delete " + Formats.count(count, "clip"),
            onConfirm = { library.delete(shown) },
            onDismiss = { confirmingAll = false },
        )
    }
}

/** Select and Delete all, out of the way of the rows. */
@Composable
private fun ClipMenu(filter: EventFilter, hasShown: Boolean, deleting: Boolean, onSelect: () -> Unit, onDeleteAll: () -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { open = true }) { Icon(Icons.Filled.MoreVert, contentDescription = "Clip actions") }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            DropdownMenuItem(
                text = { Text("Select clips") },
                leadingIcon = { Icon(Icons.Outlined.CheckCircle, contentDescription = null) },
                enabled = hasShown,
                onClick = {
                    open = false
                    onSelect()
                },
            )
            val enabled = hasShown && !deleting
            DropdownMenuItem(
                text = {
                    Text(
                        if (filter == EventFilter.All) "Delete all clips…" else "Delete all ${filter.label.lowercase()} clips…",
                        color = if (enabled) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f),
                    )
                },
                leadingIcon = {
                    Icon(
                        Icons.Filled.Delete,
                        contentDescription = null,
                        tint = if (enabled) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f),
                    )
                },
                enabled = enabled,
                onClick = {
                    open = false
                    onDeleteAll()
                },
            )
        }
    }
}

@Composable
fun ConfirmDelete(title: String, message: String, action: String, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = { Text(message) },
        confirmButton = {
            TextButton(
                onClick = {
                    onDismiss()
                    onConfirm()
                },
                colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
            ) { Text(action) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
