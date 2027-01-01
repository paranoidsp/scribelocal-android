package com.scribelocal.app.ui.screens

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AudioFile
import androidx.compose.material.icons.filled.CloseFullscreen
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.OpenInFull
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.scribelocal.app.ScribeLocalApp
import com.scribelocal.app.audio.AudioImportHelper
import com.scribelocal.app.audio.RecordingPhase
import com.scribelocal.app.audio.RecordingStateHolder
import com.scribelocal.app.audio.RecordingUiState
import com.scribelocal.app.data.db.MeetingEntity
import com.scribelocal.app.data.db.MeetingStatus
import com.scribelocal.app.data.models.ModelInstallState
import com.scribelocal.app.service.RecordingService
import com.scribelocal.app.service.TranscriptionService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

@OptIn(ExperimentalMaterial3Api::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
fun MeetingsScreen(
    onOpenMeeting: (String) -> Unit,
    onOpenModelsTab: () -> Unit,
    sharedAudioUri: android.net.Uri? = null,
    onConsumeSharedAudio: () -> Unit = {}
) {
    val context = LocalContext.current
    val app = context.applicationContext as ScribeLocalApp
    val scope = rememberCoroutineScope()

    val meetings by app.database.meetingDao().observeAllMeetings().collectAsState(initial = emptyList())
    val recordingState by RecordingStateHolder.state.collectAsState()
    val modelStates by app.modelManager.states.collectAsState()
    val settings by app.settingsRepository.settingsFlow.collectAsState(initial = null)

    var searchQuery by remember { mutableStateOf("") }
    var expandLiveTranscript by remember { mutableStateOf(false) }
    var importStatus by remember { mutableStateOf<String?>(null) }
    var showQuickSetupDialog by remember { mutableStateOf(false) }

    LaunchedEffect(recordingState.phase) {
        if (recordingState.phase == RecordingPhase.IDLE) {
            expandLiveTranscript = false
        }
    }

    val activeModelInstalled = settings?.let {
        modelStates[it.activeAsrModelId] is ModelInstallState.Installed
    } ?: false
    val downloadingEntry = modelStates.entries.firstOrNull { it.value is ModelInstallState.Downloading }

    fun importAudioUri(uri: android.net.Uri) {
        scope.launch {
            importStatus = "Importing & converting audio to 16 kHz WAV…"
            try {
                val meetingId = UUID.randomUUID().toString()
                val imported = withContext(Dispatchers.IO) {
                    AudioImportHelper.importTo16kMonoWav(context, uri)
                }

                withContext(Dispatchers.IO) {
                    app.database.meetingDao().upsertMeeting(
                        MeetingEntity(
                            id = meetingId,
                            title = imported.title,
                            createdAtMs = System.currentTimeMillis(),
                            durationMs = imported.durationMs,
                            audioPath = imported.audioPath,
                            status = MeetingStatus.RECORDED
                        )
                    )
                }

                importStatus = null
                if (activeModelInstalled) {
                    TranscriptionService.start(context, meetingId)
                }
                onOpenMeeting(meetingId)
            } catch (e: Exception) {
                importStatus = "Import failed: ${e.message ?: "unsupported audio"}"
            }
        }
    }

    LaunchedEffect(sharedAudioUri) {
        if (sharedAudioUri != null) {
            onConsumeSharedAudio()
            importAudioUri(sharedAudioUri)
        }
    }

    val importLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) importAudioUri(uri)
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) { grants ->
        val micGranted = grants[Manifest.permission.RECORD_AUDIO] == true ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        if (micGranted) {
            RecordingService.start(context)
        }
    }

    fun startRecordingWithPermissionCheck() {
        val needed = mutableListOf<String>()
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            needed.add(Manifest.permission.RECORD_AUDIO)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            needed.add(Manifest.permission.POST_NOTIFICATIONS)
        }
        if (needed.isEmpty()) {
            RecordingService.start(context)
        } else {
            permissionLauncher.launch(needed.toTypedArray())
        }
    }

    val filteredMeetings = remember(meetings, searchQuery) {
        if (searchQuery.isBlank()) meetings
        else meetings.filter {
            it.title.contains(searchQuery, ignoreCase = true) ||
                it.summarySnippet.contains(searchQuery, ignoreCase = true)
        }
    }

    val canImport = importStatus == null || importStatus?.startsWith("Import failed") == true

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text("ScribeLocal", fontWeight = FontWeight.Bold)
                        Text(
                            "v${com.scribelocal.app.BuildConfig.VERSION_NAME} • 100% Offline Meeting Notes",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            )
        },
        floatingActionButton = {
            if (recordingState.phase == RecordingPhase.IDLE) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    ExtendedFloatingActionButton(
                        onClick = {
                            if (canImport) importLauncher.launch(arrayOf("audio/*"))
                        },
                        icon = { Icon(Icons.Default.AudioFile, contentDescription = "Import Audio") },
                        text = { Text("Import Audio") },
                        containerColor = MaterialTheme.colorScheme.secondaryContainer,
                        contentColor = MaterialTheme.colorScheme.onSecondaryContainer
                    )
                    ExtendedFloatingActionButton(
                        onClick = { startRecordingWithPermissionCheck() },
                        icon = { Icon(Icons.Default.Mic, contentDescription = "Record") },
                        text = { Text("Record") },
                        containerColor = MaterialTheme.colorScheme.primary,
                        contentColor = MaterialTheme.colorScheme.onPrimary
                    )
                }
            }
        }
    ) { innerPadding ->
        if (recordingState.phase != RecordingPhase.IDLE && expandLiveTranscript) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .padding(16.dp)
            ) {
                ActiveRecordingCard(
                    state = recordingState,
                    expanded = true,
                    onToggleExpand = { expandLiveTranscript = false },
                    onPause = { RecordingService.pause(context) },
                    onResume = { RecordingService.resume(context) },
                    onStop = { RecordingService.stop(context) },
                    modifier = Modifier.fillMaxSize()
                )
            }
        } else {
            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding),
                contentPadding = PaddingValues(16.dp, 8.dp, 16.dp, 96.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                if (settings != null && recordingState.phase == RecordingPhase.IDLE) {
                    item(key = "quick_setup_bar") {
                        val s = settings!!
                        val langLabel = com.scribelocal.app.data.settings.AppSettings.formatLanguageSummary(s.transcriptionLanguage)
                        val spkLabel = if (s.expectedSpeakers == 0) "Auto speakers" else "${s.expectedSpeakers} speakers"
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            tonalElevation = 2.dp,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { showQuickSetupDialog = true }
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)
                            ) {
                                Text(
                                    "$langLabel  •  $spkLabel",
                                    style = MaterialTheme.typography.labelLarge,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                                Text(
                                    "Change",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.primary,
                                    fontWeight = FontWeight.SemiBold
                                )
                            }
                        }
                    }
                }

                if (importStatus != null) {
                    item(key = "import_banner") {
                        Card(
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer),
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(modifier = Modifier.padding(14.dp)) {
                                Text(importStatus!!, style = MaterialTheme.typography.bodySmall)
                                if (!importStatus!!.startsWith("Import failed")) {
                                    Spacer(Modifier.height(6.dp))
                                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                                }
                            }
                        }
                    }
                }

                if (recordingState.phase != RecordingPhase.IDLE) {
                    item(key = "active_recording") {
                        ActiveRecordingCard(
                            state = recordingState,
                            expanded = false,
                            onToggleExpand = { expandLiveTranscript = true },
                            onPause = { RecordingService.pause(context) },
                            onResume = { RecordingService.resume(context) },
                            onStop = { RecordingService.stop(context) }
                        )
                    }
                }

                if (downloadingEntry != null) {
                    val dlSpec = com.scribelocal.app.data.models.ModelCatalog.findById(downloadingEntry.key)
                    val dlState = downloadingEntry.value as ModelInstallState.Downloading
                    item(key = "bg_model_download") {
                        Card(
                            colors = CardDefaults.cardColors(
                                containerColor = MaterialTheme.colorScheme.secondaryContainer
                            ),
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onOpenModelsTab() }
                        ) {
                            Column(modifier = Modifier.padding(14.dp)) {
                                Text(
                                    "Preparing offline models: ${dlSpec?.name ?: downloadingEntry.key}",
                                    style = MaterialTheme.typography.labelLarge,
                                    fontWeight = FontWeight.SemiBold,
                                    color = MaterialTheme.colorScheme.onSecondaryContainer
                                )
                                Spacer(Modifier.height(2.dp))
                                Text(
                                    "${dlState.statusText} • You can record right away.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSecondaryContainer
                                )
                                Spacer(Modifier.height(6.dp))
                                LinearProgressIndicator(
                                    progress = { dlState.progress.coerceIn(0f, 1f) },
                                    modifier = Modifier.fillMaxWidth()
                                )
                            }
                        }
                    }
                }

                if (meetings.isNotEmpty()) {
                    item(key = "search_bar") {
                        OutlinedTextField(
                            value = searchQuery,
                            onValueChange = { searchQuery = it },
                            modifier = Modifier.fillMaxWidth(),
                            placeholder = { Text("Search meetings…") },
                            leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                            singleLine = true,
                            shape = RoundedCornerShape(12.dp)
                        )
                    }
                }

                if (filteredMeetings.isEmpty()) {
                    item(key = "empty_state") {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 64.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                Icon(
                                    Icons.Default.GraphicEq,
                                    contentDescription = null,
                                    modifier = Modifier.size(56.dp),
                                    tint = MaterialTheme.colorScheme.primary.copy(alpha = 0.6f)
                                )
                                Spacer(Modifier.height(12.dp))
                                Text(
                                    "No meetings recorded yet",
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.Medium
                                )
                                Spacer(Modifier.height(4.dp))
                                Text(
                                    "Tap Record Meeting to capture long in-person meetings in the background.",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                } else {
                    items(filteredMeetings, key = { it.id }) { meeting ->
                        MeetingCard(
                            meeting = meeting,
                            onClick = {
                                if (meeting.status != MeetingStatus.RECORDING) {
                                    onOpenMeeting(meeting.id)
                                }
                            },
                            onTranscribe = {
                                if (activeModelInstalled) {
                                    TranscriptionService.start(context, meeting.id)
                                } else {
                                    onOpenModelsTab()
                                }
                            },
                            onDelete = {
                                scope.launch(Dispatchers.IO) {
                                    com.scribelocal.app.audio.AudioStorageHelper.deleteAudio(context, meeting.audioPath)
                                    app.database.meetingDao().deleteMeeting(meeting.id)
                                }
                            }
                        )
                    }
                }
            }
        }
    }

    if (showQuickSetupDialog && settings != null) {
        val currentSettings = settings!!
        var pickedLangs by remember(currentSettings) { mutableStateOf(currentSettings.selectedLanguages) }
        var pickedSpeakers by remember(currentSettings) { mutableStateOf(currentSettings.expectedSpeakers) }
        val langChoices = com.scribelocal.app.data.models.ModelCatalog.supportedLanguages.filter { it.code != "auto" }

        androidx.compose.material3.AlertDialog(
            onDismissRequest = { showQuickSetupDialog = false },
            title = { Text("Meeting Languages & Speakers") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Expected Languages (select 1 or more)", style = MaterialTheme.typography.labelLarge)
                    androidx.compose.foundation.layout.FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        langChoices.forEach { lang ->
                            val selected = lang.code in pickedLangs
                            androidx.compose.material3.FilterChip(
                                selected = selected,
                                onClick = {
                                    pickedLangs = if (selected) pickedLangs - lang.code else pickedLangs + lang.code
                                },
                                label = { Text("${lang.displayName} (${lang.nativeName})") }
                            )
                        }
                    }
                    Text(
                        when (pickedLangs.size) {
                            0 -> "Auto-detect across all Whisper languages."
                            1 -> "Locked to ${com.scribelocal.app.data.settings.AppSettings.formatLanguageSummary(pickedLangs.first())} for highest accuracy."
                            else -> "Constrained to ${pickedLangs.joinToString(" + ") { it.uppercase() }} — prevents drift into unrelated languages."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )

                    Text("Number of Speakers", style = MaterialTheme.typography.labelLarge)
                    androidx.compose.foundation.layout.FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        listOf(0, 1, 2, 3, 4, 5, 6).forEach { count ->
                            androidx.compose.material3.FilterChip(
                                selected = pickedSpeakers == count,
                                onClick = { pickedSpeakers = count },
                                label = { Text(if (count == 0) "Auto" else "$count") }
                            )
                        }
                    }
                }
            },
            confirmButton = {
                androidx.compose.material3.TextButton(onClick = {
                    scope.launch {
                        app.settingsRepository.setSelectedLanguages(pickedLangs)
                        app.settingsRepository.setExpectedSpeakers(pickedSpeakers)
                    }
                    showQuickSetupDialog = false
                }) { Text("Save") }
            },
            dismissButton = {
                androidx.compose.material3.TextButton(onClick = { showQuickSetupDialog = false }) { Text("Cancel") }
            }
        )
    }
}

@Composable
private fun ActiveRecordingCard(
    state: RecordingUiState,
    expanded: Boolean,
    onToggleExpand: () -> Unit,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onStop: () -> Unit,
    modifier: Modifier = Modifier
) {
    val isPaused = state.phase == RecordingPhase.PAUSED
    val listState = rememberLazyListState()
    val scrollScope = rememberCoroutineScope()
    val isNearBottom by androidx.compose.runtime.remember {
        androidx.compose.runtime.derivedStateOf {
            val total = listState.layoutInfo.totalItemsCount
            if (total == 0) true
            else {
                val lastVisible = listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0
                lastVisible >= total - 2
            }
        }
    }

    LaunchedEffect(state.liveLines.size, state.livePartialText.isNotBlank()) {
        val total = listState.layoutInfo.totalItemsCount
        if (isNearBottom && total > 0) {
            listState.animateScrollToItem(total - 1)
        }
    }

    Card(
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant
        ),
        shape = RoundedCornerShape(20.dp),
        modifier = modifier
            .fillMaxWidth()
            .animateContentSize()
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                    Box(
                        modifier = Modifier
                            .size(12.dp)
                            .clip(CircleShape)
                            .background(if (isPaused) Color(0xFFF59E0B) else Color(0xFFEF4444))
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = if (isPaused) "Recording Paused" else "Recording Live",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                }
                Text(
                    text = RecordingService.formatDuration(state.elapsedMs),
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold
                )
                IconButton(onClick = onToggleExpand) {
                    Icon(
                        if (expanded) Icons.Default.CloseFullscreen else Icons.Default.OpenInFull,
                        contentDescription = if (expanded) "Show meetings list" else "Full-screen live transcript"
                    )
                }
            }

            Spacer(Modifier.height(8.dp))
            LinearProgressIndicator(
                progress = { state.amplitude.coerceIn(0.05f, 1f) },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(6.dp)
                    .clip(RoundedCornerShape(4.dp))
            )

            Spacer(Modifier.height(12.dp))

            // Live On-Screen Transcript Box (full-height scrollable when expanded)
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = MaterialTheme.colorScheme.surface,
                modifier = if (expanded) {
                    Modifier
                        .fillMaxWidth()
                        .weight(1f)
                } else {
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 200.dp, max = 320.dp)
                }
            ) {
                Box(modifier = Modifier.fillMaxSize()) {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(12.dp)
                    ) {
                        Text(
                            text = state.liveStatus.ifBlank { "Live Transcript" },
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.primary
                        )
                        HorizontalDivider(modifier = Modifier.padding(vertical = 6.dp))

                        if (state.liveLines.isEmpty() && state.livePartialText.isBlank()) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .weight(1f),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    "Speak naturally — live captions appear here as you talk.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        } else {
                            LazyColumn(
                                state = listState,
                                verticalArrangement = Arrangement.spacedBy(10.dp),
                                contentPadding = PaddingValues(bottom = 28.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .weight(1f)
                            ) {
                                items(state.liveLines, key = { it.id }) { line ->
                                    Column(modifier = Modifier.fillMaxWidth()) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                                        ) {
                                            if (line.speakerIndex >= 0) {
                                                val spkColor = com.scribelocal.app.ui.theme.speakerColor(line.speakerIndex)
                                                Text(
                                                    text = "Speaker ${line.speakerIndex + 1}",
                                                    style = MaterialTheme.typography.labelSmall,
                                                    fontWeight = FontWeight.Bold,
                                                    color = spkColor
                                                )
                                            }
                                            Text(
                                                text = RecordingService.formatDuration(line.startMs),
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                        Text(
                                            text = line.text,
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = MaterialTheme.colorScheme.onSurface
                                        )
                                    }
                                }
                                if (state.livePartialText.isNotBlank()) {
                                    item(key = "live_partial") {
                                        Text(
                                            text = "${state.livePartialText}…",
                                            style = MaterialTheme.typography.bodyMedium,
                                            fontStyle = androidx.compose.ui.text.font.FontStyle.Italic,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                }
                            }
                        }
                    }

                    if (!isNearBottom && state.liveLines.isNotEmpty()) {
                        Surface(
                            shape = RoundedCornerShape(20.dp),
                            color = MaterialTheme.colorScheme.primary,
                            shadowElevation = 4.dp,
                            modifier = Modifier
                                .align(Alignment.BottomEnd)
                                .padding(10.dp)
                                .clickable {
                                    val total = listState.layoutInfo.totalItemsCount
                                    if (total > 0) {
                                        scrollScope.launch {
                                            listState.animateScrollToItem(total - 1)
                                        }
                                    }
                                }
                        ) {
                            Text(
                                text = "Latest ↓",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onPrimary,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                            )
                        }
                    }
                }
            }

            Spacer(Modifier.height(12.dp))

            Row(
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                FilledTonalButton(
                    onClick = if (isPaused) onResume else onPause,
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(
                        if (isPaused) Icons.Default.PlayArrow else Icons.Default.Pause,
                        contentDescription = null
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(if (isPaused) "Resume" else "Pause")
                }
                Button(
                    onClick = onStop,
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(Icons.Default.Stop, contentDescription = null)
                    Spacer(Modifier.width(6.dp))
                    Text("Stop & Save")
                }
            }
        }
    }
}

@Composable
private fun MeetingCard(
    meeting: MeetingEntity,
    onClick: () -> Unit,
    onTranscribe: () -> Unit,
    onDelete: () -> Unit
) {
    val dateStr = remember(meeting.createdAtMs) {
        SimpleDateFormat("MMM d, yyyy • h:mm a", Locale.getDefault()).format(Date(meeting.createdAtMs))
    }

    Card(
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        meeting.title,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        "$dateStr • ${RecordingService.formatDuration(meeting.durationMs)}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                if (meeting.status != MeetingStatus.RECORDING && meeting.status != MeetingStatus.TRANSCRIBING) {
                    IconButton(onClick = onDelete) {
                        Icon(
                            Icons.Default.Delete,
                            contentDescription = "Delete meeting",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            if (meeting.status == MeetingStatus.TRANSCRIBING) {
                Spacer(Modifier.height(10.dp))
                Text(
                    meeting.progressStage.ifBlank { "Transcribing locally…" },
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary
                )
                Spacer(Modifier.height(4.dp))
                LinearProgressIndicator(
                    progress = { (meeting.progressPercent / 100f).coerceIn(0f, 1f) },
                    modifier = Modifier.fillMaxWidth()
                )
            } else if (meeting.status == MeetingStatus.FAILED) {
                Spacer(Modifier.height(8.dp))
                Text(
                    meeting.errorMessage ?: "Transcription failed",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error
                )
                Spacer(Modifier.height(6.dp))
                FilledTonalButton(onClick = onTranscribe) {
                    Text("Retry Transcription")
                }
            } else if (meeting.status == MeetingStatus.RECORDED) {
                Spacer(Modifier.height(8.dp))
                FilledTonalButton(onClick = onTranscribe) {
                    Text("Transcribe & Separate Speakers")
                }
            } else if (meeting.status == MeetingStatus.COMPLETED) {
                if (meeting.summarySnippet.isNotBlank()) {
                    Spacer(Modifier.height(8.dp))
                    Text(
                        meeting.summarySnippet,
                        style = MaterialTheme.typography.bodySmall,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (meeting.speakerCount > 0) {
                        AssistChip(
                            onClick = onClick,
                            label = { Text("${meeting.speakerCount} speakers") }
                        )
                    }
                    meeting.modelUsed?.let { model ->
                        AssistChip(
                            onClick = onClick,
                            label = { Text(model, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                        )
                    }
                }
            }
        }
    }
}
