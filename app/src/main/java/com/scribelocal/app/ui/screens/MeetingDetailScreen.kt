package com.scribelocal.app.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.media.MediaPlayer
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Analytics
import androidx.compose.material.icons.filled.AudioFile
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Groups
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PersonAdd
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.scribelocal.app.ScribeLocalApp
import com.scribelocal.app.data.db.MeetingStatus
import com.scribelocal.app.data.db.SpeakerLabelEntity
import com.scribelocal.app.data.db.TranscriptRunEntity
import com.scribelocal.app.data.db.TranscriptSegmentEntity
import com.scribelocal.app.data.models.ModelCatalog
import com.scribelocal.app.data.models.ModelInstallState
import com.scribelocal.app.data.settings.AppSettings
import com.scribelocal.app.service.RecordingService
import com.scribelocal.app.service.TranscriptionService
import com.scribelocal.app.ui.theme.speakerColor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MeetingDetailScreen(
    meetingId: String,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    val app = context.applicationContext as ScribeLocalApp
    val scope = rememberCoroutineScope()

    val meeting by app.database.meetingDao().observeMeeting(meetingId).collectAsState(initial = null)
    val runs by app.database.meetingDao().observeRuns(meetingId).collectAsState(initial = emptyList())
    val allSegments by app.database.meetingDao().observeAllSegments(meetingId).collectAsState(initial = emptyList())
    val speakerLabels by app.database.meetingDao().observeSpeakerLabels(meetingId).collectAsState(initial = emptyList())
    val modelStates by app.modelManager.states.collectAsState()
    val settings by app.settingsRepository.settingsFlow.collectAsState(initial = null)

    val advancedEnabled = settings?.enableAdvancedStats == true

    // Track which run is currently being inspected (defaults to meeting.activeRunId or latest run)
    var selectedRunId by remember { mutableStateOf<String?>(null) }
    val effectiveRunId = remember(selectedRunId, meeting?.activeRunId, runs) {
        when {
            selectedRunId != null && runs.any { it.runId == selectedRunId } -> selectedRunId
            meeting?.activeRunId != null && runs.any { it.runId == meeting?.activeRunId } -> meeting?.activeRunId
            runs.isNotEmpty() -> runs.first().runId
            else -> null
        }
    }
    val currentRun = remember(effectiveRunId, runs) {
        runs.find { it.runId == effectiveRunId }
    }
    val segments = remember(allSegments, effectiveRunId) {
        if (effectiveRunId == null) {
            allSegments
        } else {
            val filtered = allSegments.filter { it.runId == effectiveRunId }
            filtered.ifEmpty { allSegments.filter { it.runId == "legacy" } }
        }
    }

    val speakerNameMap = remember(speakerLabels) {
        speakerLabels.associate { it.speakerIndex to it.displayName }
    }

    fun displaySpeaker(idx: Int): String {
        if (idx < 0) return "Transcript"
        return speakerNameMap[idx] ?: "Speaker ${idx + 1}"
    }

    // Audio player state
    var isPlaying by remember { mutableStateOf(false) }
    var currentPosMs by remember { mutableIntStateOf(0) }
    var totalDurMs by remember { mutableIntStateOf(1) }
    val mediaPlayer = remember { MediaPlayer() }
    var playerPrepared by remember { mutableStateOf(false) }

    LaunchedEffect(meeting?.audioPath) {
        val path = meeting?.audioPath ?: return@LaunchedEffect
        runCatching {
            mediaPlayer.reset()
            if (com.scribelocal.app.audio.AudioStorageHelper.isContentUri(path)) {
                mediaPlayer.setDataSource(context, android.net.Uri.parse(path))
            } else {
                mediaPlayer.setDataSource(path)
            }
            mediaPlayer.prepare()
            totalDurMs = mediaPlayer.duration.coerceAtLeast(1)
            playerPrepared = true
            mediaPlayer.setOnCompletionListener {
                isPlaying = false
                currentPosMs = 0
            }
        }
    }

    LaunchedEffect(isPlaying) {
        while (isPlaying && playerPrepared) {
            currentPosMs = runCatching { mediaPlayer.currentPosition }.getOrDefault(0)
            delay(200)
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            runCatching {
                if (mediaPlayer.isPlaying) mediaPlayer.stop()
                mediaPlayer.release()
            }
        }
    }

    var showRenameTitle by remember { mutableStateOf(false) }
    var editingSpeakerIndex by remember { mutableStateOf<Int?>(null) }
    var editingSegment by remember { mutableStateOf<TranscriptSegmentEntity?>(null) }
    var showRunsSheet by remember { mutableStateOf(false) }
    var showRetranscribeDialog by remember { mutableStateOf(false) }
    var showFixSpeakersDialog by remember { mutableStateOf(false) }
    var showShareSheet by remember { mutableStateOf(false) }
    var showStatsExpanded by remember { mutableStateOf(false) }
    val snackbarHostState = remember { SnackbarHostState() }

    fun buildTranscriptMarkdown(): String {
        val m = meeting ?: return ""
        return buildString {
            appendLine("# ${m.title}")
            currentRun?.let { run ->
                appendLine("_Model: ${run.modelName} • Language: ${run.languageRequested}_")
            }
            appendLine()
            for (seg in segments) {
                val ts = RecordingService.formatDuration(seg.startMs)
                appendLine("**${displaySpeaker(seg.speakerIndex)}** ($ts)")
                appendLine(seg.text)
                appendLine()
            }
        }
    }

    fun shareAudio() {
        val m = meeting ?: return
        val uri = com.scribelocal.app.audio.AudioStorageHelper.getShareableAudioUri(context, m.audioPath) ?: return
        val safeTitle = m.title.replace(Regex("[^a-zA-Z0-9._ -]"), "_").trim().ifBlank { "Meeting" }
        val fileName = "$safeTitle.wav"
        val shareIntent = Intent(Intent.ACTION_SEND).apply {
            type = "audio/wav"
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, fileName)
            putExtra(Intent.EXTRA_TITLE, fileName)
            clipData = ClipData.newUri(context.contentResolver, fileName, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        val chooser = Intent.createChooser(shareIntent, "Share Audio Recording").apply {
            putExtra(Intent.EXTRA_TITLE, fileName)
        }
        context.startActivity(chooser)
    }

    fun shareTranscript() {
        val m = meeting ?: return
        val md = buildTranscriptMarkdown()
        val shareIntent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, m.title)
            putExtra(Intent.EXTRA_TITLE, m.title)
            putExtra(Intent.EXTRA_TEXT, md)
        }
        val chooser = Intent.createChooser(shareIntent, "Share Transcript").apply {
            putExtra(Intent.EXTRA_TITLE, m.title)
        }
        context.startActivity(chooser)
    }

    fun copyTranscript() {
        val m = meeting ?: return
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
        cm.setPrimaryClip(ClipData.newPlainText(m.title, buildTranscriptMarkdown()))
        scope.launch {
            snackbarHostState.showSnackbar("Transcript copied to clipboard")
        }
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        meeting?.title ?: "Meeting",
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                },
                actions = {
                    IconButton(onClick = { showRenameTitle = true }) {
                        Icon(Icons.Default.Edit, contentDescription = "Rename meeting")
                    }
                    IconButton(onClick = { showRetranscribeDialog = true }) {
                        Icon(Icons.Default.Refresh, contentDescription = "Re-transcribe / Run model")
                    }
                    if (meeting != null) {
                        IconButton(onClick = { showShareSheet = true }) {
                            Icon(Icons.Default.Share, contentDescription = "Share meeting")
                        }
                    }
                }
            )
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            // Audio player bar
            Surface(
                tonalElevation = 2.dp,
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp)
                ) {
                    FilledIconButton(
                        onClick = {
                            if (!playerPrepared) return@FilledIconButton
                            if (isPlaying) {
                                mediaPlayer.pause()
                                isPlaying = false
                            } else {
                                mediaPlayer.start()
                                isPlaying = true
                            }
                        }
                    ) {
                        Icon(
                            if (isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                            contentDescription = if (isPlaying) "Pause" else "Play"
                        )
                    }
                    Spacer(Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Slider(
                            value = currentPosMs.toFloat(),
                            onValueChange = { pos ->
                                currentPosMs = pos.toInt()
                                if (playerPrepared) mediaPlayer.seekTo(currentPosMs)
                            },
                            valueRange = 0f..totalDurMs.toFloat()
                        )
                        Row(
                            horizontalArrangement = Arrangement.SpaceBetween,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                RecordingService.formatDuration(currentPosMs.toLong()),
                                style = MaterialTheme.typography.labelSmall
                            )
                            Text(
                                RecordingService.formatDuration(totalDurMs.toLong()),
                                style = MaterialTheme.typography.labelSmall
                            )
                        }
                    }
                }
            }

            if (meeting?.status == MeetingStatus.TRANSCRIBING) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Text(
                        meeting?.progressStage ?: "Transcribing…",
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.primary
                    )
                    Spacer(Modifier.height(6.dp))
                    LinearProgressIndicator(
                        progress = { ((meeting?.progressPercent ?: 0) / 100f).coerceIn(0f, 1f) },
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }

            // Clean, scannable Run Selector bar (always visible when runs exist)
            if (currentRun != null && (runs.size > 1 || advancedEnabled)) {
                val isPreferred = currentRun.runId == meeting?.activeRunId
                Surface(
                    tonalElevation = 1.dp,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { showRunsSheet = true }
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp)
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = if (isPreferred) "★ ${currentRun.modelName}" else currentRun.modelName,
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = formatRunSummaryLine(currentRun),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        Spacer(Modifier.width(8.dp))
                        Surface(
                            shape = RoundedCornerShape(20.dp),
                            color = MaterialTheme.colorScheme.secondaryContainer
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                            ) {
                                Text(
                                    text = if (runs.size > 1) "${runs.size} runs" else "Run info",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                                    fontWeight = FontWeight.Medium
                                )
                                Icon(
                                    Icons.Default.KeyboardArrowDown,
                                    contentDescription = "Switch run",
                                    tint = MaterialTheme.colorScheme.onSecondaryContainer,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                    }
                }
                HorizontalDivider()
            }

            if (segments.isEmpty() && meeting?.status != MeetingStatus.TRANSCRIBING) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(32.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(
                            when (meeting?.status) {
                                MeetingStatus.FAILED -> meeting?.errorMessage ?: "Transcription failed"
                                MeetingStatus.COMPLETED -> "No speech was detected in this recording."
                                else -> "No transcript yet"
                            },
                            style = MaterialTheme.typography.titleMedium
                        )
                        Spacer(Modifier.height(12.dp))
                        TextButton(onClick = { showRetranscribeDialog = true }) {
                            Text("Transcribe Now")
                        }
                    }
                }
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    if (advancedEnabled && currentRun != null) {
                        item(key = "stats_${currentRun.runId}") {
                            RunStatsCard(
                                run = currentRun,
                                isPreferred = currentRun.runId == meeting?.activeRunId,
                                canDelete = runs.size > 1,
                                expanded = showStatsExpanded,
                                onToggleExpand = { showStatsExpanded = !showStatsExpanded },
                                displaySpeaker = ::displaySpeaker,
                                onSetPreferred = {
                                    scope.launch(Dispatchers.IO) {
                                        app.database.meetingDao().setActiveRun(meetingId, currentRun.runId)
                                    }
                                },
                                onDeleteRun = {
                                    scope.launch(Dispatchers.IO) {
                                        app.database.meetingDao().deleteRunAndFallback(meetingId, currentRun.runId)
                                        selectedRunId = null
                                    }
                                }
                            )
                        }
                    }

                    item(key = "hint") {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                "Tap a speaker to change or rename. Tap text to jump audio.",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.weight(1f)
                            )
                            val detectedSpeakers = segments.map { it.speakerIndex }.filter { it >= 0 }.distinct().size
                            AssistChip(
                                onClick = { showFixSpeakersDialog = true },
                                leadingIcon = {
                                    Icon(Icons.Default.Groups, contentDescription = null, modifier = Modifier.size(16.dp))
                                },
                                label = {
                                    Text(
                                        if (detectedSpeakers > 0) "$detectedSpeakers spk • Fix" else "Fix Speakers"
                                    )
                                }
                            )
                        }
                    }
                    items(segments, key = { it.id }) { seg ->
                        TranscriptSegmentCard(
                            segment = seg,
                            speakerName = displaySpeaker(seg.speakerIndex),
                            onSpeakerClick = {
                                editingSegment = seg
                            },
                            onJumpToTime = {
                                if (playerPrepared) {
                                    mediaPlayer.seekTo(seg.startMs.toInt().coerceAtMost(totalDurMs))
                                    currentPosMs = seg.startMs.toInt()
                                    if (!isPlaying) {
                                        mediaPlayer.start()
                                        isPlaying = true
                                    }
                                }
                            }
                        )
                    }
                }
            }
        }
    }

    if (showShareSheet && meeting != null) {
        val m = meeting!!
        val wordCount = remember(segments) {
            segments.sumOf { it.text.split(Regex("\\s+")).count { w -> w.isNotBlank() } }
        }
        ModalBottomSheet(
            onDismissRequest = { showShareSheet = false }
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 24.dp)
            ) {
                Column(modifier = Modifier.padding(horizontal = 20.dp, vertical = 6.dp)) {
                    Text(
                        "Share Meeting",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        "${m.title} • ${RecordingService.formatDuration(m.durationMs)}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Spacer(Modifier.height(8.dp))
                HorizontalDivider()

                if (segments.isNotEmpty()) {
                    ListItem(
                        headlineContent = { Text("Share Transcript") },
                        supportingContent = {
                            val modelTag = currentRun?.modelName?.let { " • $it" } ?: ""
                            Text("$wordCount words (Markdown / text)$modelTag")
                        },
                        leadingContent = {
                            Icon(Icons.Default.Description, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                        },
                        modifier = Modifier.clickable {
                            showShareSheet = false
                            shareTranscript()
                        }
                    )
                    ListItem(
                        headlineContent = { Text("Copy Transcript") },
                        supportingContent = { Text("Copy formatted transcript to clipboard") },
                        leadingContent = {
                            Icon(Icons.Default.ContentCopy, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                        },
                        modifier = Modifier.clickable {
                            showShareSheet = false
                            copyTranscript()
                        }
                    )
                }

                ListItem(
                    headlineContent = { Text("Share Audio Recording (.wav)") },
                    supportingContent = {
                        Text("${RecordingService.formatDuration(m.durationMs)} • 16 kHz mono WAV")
                    },
                    leadingContent = {
                        Icon(Icons.Default.AudioFile, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                    },
                    modifier = Modifier.clickable {
                        showShareSheet = false
                        shareAudio()
                    }
                )
            }
        }
    }

    if (showRunsSheet && runs.isNotEmpty()) {
        ModalBottomSheet(
            onDismissRequest = { showRunsSheet = false }
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp)
                    .padding(bottom = 24.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column {
                        Text(
                            "Transcript Runs (${runs.size})",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            "Compare runs by model, languages, and speaker settings",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    TextButton(onClick = {
                        showRunsSheet = false
                        showRetranscribeDialog = true
                    }) {
                        Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("New Run")
                    }
                }
                Spacer(Modifier.height(10.dp))

                LazyColumn(
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    items(runs, key = { it.runId }) { run ->
                        val isViewing = run.runId == effectiveRunId
                        val isPreferred = run.runId == meeting?.activeRunId
                        Card(
                            shape = RoundedCornerShape(14.dp),
                            border = if (isViewing) BorderStroke(1.5.dp, MaterialTheme.colorScheme.primary) else null,
                            colors = CardDefaults.cardColors(
                                containerColor = if (isViewing) {
                                    MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f)
                                } else {
                                    MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f)
                                }
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    selectedRunId = run.runId
                                    showRunsSheet = false
                                }
                        ) {
                            Column(modifier = Modifier.padding(14.dp)) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Text(
                                        text = if (isPreferred) "★ ${run.modelName}" else run.modelName,
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.Bold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f)
                                    )
                                    if (isViewing) {
                                        Surface(
                                            shape = RoundedCornerShape(8.dp),
                                            color = MaterialTheme.colorScheme.primary
                                        ) {
                                            Text(
                                                "Viewing",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.onPrimary,
                                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                                            )
                                        }
                                    }
                                }
                                Spacer(Modifier.height(4.dp))
                                Text(
                                    text = "Lang: ${formatRunLanguageLabel(run.languageRequested)}  •  Speakers: ${formatRunSpeakersLabel(run)}",
                                    style = MaterialTheme.typography.bodySmall,
                                    fontWeight = FontWeight.Medium
                                )
                                Spacer(Modifier.height(2.dp))
                                Text(
                                    text = "${run.wordCount} words • ${run.segmentCount} turns • ${formatRunTimestamp(run.createdAtMs)}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                if (!isPreferred || runs.size > 1) {
                                    Row(
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        modifier = Modifier.padding(top = 6.dp)
                                    ) {
                                        if (!isPreferred) {
                                            TextButton(
                                                onClick = {
                                                    scope.launch(Dispatchers.IO) {
                                                        app.database.meetingDao().setActiveRun(meetingId, run.runId)
                                                    }
                                                }
                                            ) {
                                                Icon(Icons.Default.Star, contentDescription = null, modifier = Modifier.size(16.dp))
                                                Spacer(Modifier.width(4.dp))
                                                Text("Set Preferred")
                                            }
                                        }
                                        if (runs.size > 1) {
                                            TextButton(
                                                onClick = {
                                                    scope.launch(Dispatchers.IO) {
                                                        app.database.meetingDao().deleteRunAndFallback(meetingId, run.runId)
                                                        if (selectedRunId == run.runId) selectedRunId = null
                                                    }
                                                }
                                            ) {
                                                Icon(Icons.Default.Delete, contentDescription = null, modifier = Modifier.size(16.dp))
                                                Spacer(Modifier.width(4.dp))
                                                Text("Delete")
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    editingSegment?.let { seg ->
        val existingSpeakerIndices = remember(segments, speakerLabels) {
            (segments.map { it.speakerIndex } + speakerLabels.map { it.speakerIndex })
                .filter { it >= 0 }
                .distinct()
                .sorted()
                .ifEmpty { listOf(0) }
        }
        val nextNewSpeakerIndex = remember(existingSpeakerIndices) {
            (existingSpeakerIndices.maxOrNull() ?: -1) + 1
        }
        var addingNewSpeaker by remember(seg.id) { mutableStateOf(false) }
        var newSpeakerName by remember(seg.id) { mutableStateOf("Speaker ${nextNewSpeakerIndex + 1}") }

        ModalBottomSheet(
            onDismissRequest = { editingSegment = null }
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 24.dp)
            ) {
                Column(modifier = Modifier.padding(horizontal = 20.dp, vertical = 6.dp)) {
                    Text(
                        "Change Speaker",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        "${RecordingService.formatDuration(seg.startMs)} • \"${seg.text}\"",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Spacer(Modifier.height(6.dp))
                HorizontalDivider()

                existingSpeakerIndices.forEach { spkIdx ->
                    val isCurrent = spkIdx == seg.speakerIndex
                    val accent = speakerColor(spkIdx)
                    ListItem(
                        headlineContent = {
                            Text(
                                text = displaySpeaker(spkIdx),
                                fontWeight = if (isCurrent) FontWeight.Bold else FontWeight.Normal,
                                color = if (isCurrent) accent else MaterialTheme.colorScheme.onSurface
                            )
                        },
                        supportingContent = if (isCurrent) {
                            { Text("Currently assigned to this turn") }
                        } else null,
                        leadingContent = {
                            Box(
                                modifier = Modifier
                                    .size(14.dp)
                                    .clip(CircleShape)
                                    .background(accent)
                            )
                        },
                        trailingContent = {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                if (isCurrent) {
                                    Icon(
                                        Icons.Default.Check,
                                        contentDescription = "Selected",
                                        tint = accent,
                                        modifier = Modifier.size(20.dp)
                                    )
                                }
                                IconButton(
                                    onClick = {
                                        editingSegment = null
                                        editingSpeakerIndex = spkIdx
                                    }
                                ) {
                                    Icon(
                                        Icons.Default.Edit,
                                        contentDescription = "Rename ${displaySpeaker(spkIdx)}",
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                            }
                        },
                        modifier = Modifier.clickable {
                            val targetRunId = seg.runId
                            scope.launch(Dispatchers.IO) {
                                app.database.meetingDao().reassignSegmentSpeaker(
                                    meetingId = meetingId,
                                    runId = targetRunId,
                                    segmentId = seg.id,
                                    newSpeakerIndex = spkIdx
                                )
                            }
                            editingSegment = null
                        }
                    )
                }

                HorizontalDivider()
                if (!addingNewSpeaker) {
                    ListItem(
                        headlineContent = { Text("Assign to new speaker") },
                        supportingContent = { Text("Create Speaker ${nextNewSpeakerIndex + 1} (or custom name)") },
                        leadingContent = {
                            Icon(
                                Icons.Default.PersonAdd,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary
                            )
                        },
                        modifier = Modifier.clickable { addingNewSpeaker = true }
                    )
                } else {
                    Column(
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 20.dp, vertical = 12.dp)
                    ) {
                        OutlinedTextField(
                            value = newSpeakerName,
                            onValueChange = { newSpeakerName = it },
                            singleLine = true,
                            label = { Text("New speaker name") },
                            modifier = Modifier.fillMaxWidth()
                        )
                        Row(
                            horizontalArrangement = Arrangement.End,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            TextButton(onClick = { addingNewSpeaker = false }) {
                                Text("Cancel")
                            }
                            Spacer(Modifier.width(8.dp))
                            OutlinedButton(
                                onClick = {
                                    val targetRunId = seg.runId
                                    val customName = newSpeakerName.trim().takeIf {
                                        it.isNotBlank() && it != "Speaker ${nextNewSpeakerIndex + 1}"
                                    }
                                    scope.launch(Dispatchers.IO) {
                                        app.database.meetingDao().reassignSegmentSpeaker(
                                            meetingId = meetingId,
                                            runId = targetRunId,
                                            segmentId = seg.id,
                                            newSpeakerIndex = nextNewSpeakerIndex,
                                            newSpeakerName = customName
                                        )
                                    }
                                    editingSegment = null
                                }
                            ) {
                                Text("Assign")
                            }
                        }
                    }
                }
            }
        }
    }

    if (showRenameTitle && meeting != null) {
        var newTitle by remember(meeting) { mutableStateOf(meeting!!.title) }
        AlertDialog(
            onDismissRequest = { showRenameTitle = false },
            title = { Text("Rename Meeting") },
            text = {
                OutlinedTextField(
                    value = newTitle,
                    onValueChange = { newTitle = it },
                    singleLine = true,
                    label = { Text("Meeting title") }
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    if (newTitle.isNotBlank()) {
                        scope.launch(Dispatchers.IO) {
                            app.database.meetingDao().renameMeeting(meetingId, newTitle.trim())
                        }
                    }
                    showRenameTitle = false
                }) { Text("Save") }
            },
            dismissButton = {
                TextButton(onClick = { showRenameTitle = false }) { Text("Cancel") }
            }
        )
    }

    editingSpeakerIndex?.let { spkIdx ->
        var newName by remember(spkIdx) { mutableStateOf(displaySpeaker(spkIdx)) }
        AlertDialog(
            onDismissRequest = { editingSpeakerIndex = null },
            title = { Text("Rename Speaker ${spkIdx + 1}") },
            text = {
                OutlinedTextField(
                    value = newName,
                    onValueChange = { newName = it },
                    singleLine = true,
                    label = { Text("Speaker name") }
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    if (newName.isNotBlank()) {
                        scope.launch(Dispatchers.IO) {
                            app.database.meetingDao().upsertSpeakerLabel(
                                SpeakerLabelEntity(meetingId, spkIdx, newName.trim())
                            )
                        }
                    }
                    editingSpeakerIndex = null
                }) { Text("Save") }
            },
            dismissButton = {
                TextButton(onClick = { editingSpeakerIndex = null }) { Text("Cancel") }
            }
        )
    }

    if (showFixSpeakersDialog && meeting != null) {
        val detectedSpeakers = segments.map { it.speakerIndex }.filter { it >= 0 }.distinct().size
        var chosenSpeakers by remember {
            mutableIntStateOf(if (detectedSpeakers in 1..6) detectedSpeakers else 2)
        }
        val diarizationReady = app.modelManager.isDiarizationReady()
        AlertDialog(
            onDismissRequest = { showFixSpeakersDialog = false },
            title = { Text("Fix Speaker Count & Re-Diarize") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (!diarizationReady) {
                        Text(
                            "Speaker diarization models are still downloading in the background. Try again once Pyannote + 3D-Speaker finish.",
                            style = MaterialTheme.typography.bodySmall
                        )
                    } else {
                        Text(
                            "Choose the actual number of speakers in this recording. ScribeLocal will re-cluster voices to fit that exact count.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.horizontalScroll(rememberScrollState())
                        ) {
                            listOf(0, 1, 2, 3, 4, 5, 6).forEach { count ->
                                FilterChip(
                                    selected = chosenSpeakers == count,
                                    onClick = { chosenSpeakers = count },
                                    label = { Text(if (count == 0) "Auto" else "$count") }
                                )
                            }
                        }
                    }
                }
            },
            confirmButton = {
                if (diarizationReady) {
                    TextButton(onClick = {
                        val modelId = currentRun?.modelId?.takeIf { app.modelManager.isInstalled(it) }
                            ?: settings?.activeAsrModelId
                        TranscriptionService.start(
                            context = context,
                            meetingId = meetingId,
                            overrideModelId = modelId,
                            overrideLanguage = currentRun?.languageRequested ?: settings?.transcriptionLanguage,
                            overrideExpectedSpeakers = chosenSpeakers
                        )
                        showFixSpeakersDialog = false
                    }) { Text("Re-Diarize") }
                }
            },
            dismissButton = {
                TextButton(onClick = { showFixSpeakersDialog = false }) { Text("Cancel") }
            }
        )
    }

    if (showRetranscribeDialog) {
        val installedAsr = ModelCatalog.asrModels().filter {
            modelStates[it.id] is ModelInstallState.Installed
        }
        var selectedModelId by remember {
            mutableStateOf(
                settings?.activeAsrModelId?.takeIf { id -> installedAsr.any { it.id == id } }
                    ?: installedAsr.firstOrNull()?.id
            )
        }
        var selectedLangs by remember {
            mutableStateOf(settings?.selectedLanguages ?: listOf("en"))
        }
        var selectedSpeakers by remember {
            mutableIntStateOf(settings?.expectedSpeakers ?: 0)
        }
        val langChoices = ModelCatalog.supportedLanguages.filter { it.code != "auto" }

        AlertDialog(
            onDismissRequest = { showRetranscribeDialog = false },
            title = { Text(if (advancedEnabled) "Run Model & Save New Transcript" else "Transcribe Meeting") },
            text = {
                if (installedAsr.isEmpty()) {
                    Text("No ASR models are downloaded yet. Open the Models tab to download Parakeet or Whisper first.")
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Select Model", style = MaterialTheme.typography.labelLarge)
                        installedAsr.forEach { spec ->
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { selectedModelId = spec.id }
                            ) {
                                RadioButton(
                                    selected = selectedModelId == spec.id,
                                    onClick = { selectedModelId = spec.id }
                                )
                                Text(spec.name, style = MaterialTheme.typography.bodyMedium)
                            }
                        }

                        val chosenSpec = selectedModelId?.let { ModelCatalog.findById(it) }
                        if (chosenSpec?.supportsLanguageSelection == true) {
                            Spacer(Modifier.height(4.dp))
                            Text("Languages (select 1 or more)", style = MaterialTheme.typography.labelLarge)
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                modifier = Modifier.horizontalScroll(rememberScrollState())
                            ) {
                                langChoices.forEach { lang ->
                                    val isSel = lang.code in selectedLangs
                                    FilterChip(
                                        selected = isSel,
                                        onClick = {
                                            selectedLangs = if (isSel) selectedLangs - lang.code else selectedLangs + lang.code
                                        },
                                        label = { Text(lang.displayName) }
                                    )
                                }
                            }
                        }

                        Spacer(Modifier.height(6.dp))
                        Text("Expected Speakers", style = MaterialTheme.typography.labelLarge)
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            modifier = Modifier.horizontalScroll(rememberScrollState())
                        ) {
                            listOf(0, 1, 2, 3, 4, 5, 6).forEach { count ->
                                FilterChip(
                                    selected = selectedSpeakers == count,
                                    onClick = { selectedSpeakers = count },
                                    label = { Text(if (count == 0) "Auto" else "$count") }
                                )
                            }
                        }
                    }
                }
            },
            confirmButton = {
                if (installedAsr.isNotEmpty() && selectedModelId != null) {
                    TextButton(onClick = {
                        val encodedLang = if (selectedLangs.isEmpty()) "auto" else selectedLangs.joinToString(",")
                        TranscriptionService.start(
                            context = context,
                            meetingId = meetingId,
                            overrideModelId = selectedModelId,
                            overrideLanguage = encodedLang,
                            overrideExpectedSpeakers = selectedSpeakers
                        )
                        showRetranscribeDialog = false
                    }) { Text("Start") }
                }
            },
            dismissButton = {
                TextButton(onClick = { showRetranscribeDialog = false }) { Text("Cancel") }
            }
        )
    }
}

@Composable
private fun RunStatsCard(
    run: TranscriptRunEntity,
    isPreferred: Boolean,
    canDelete: Boolean,
    expanded: Boolean,
    onToggleExpand: () -> Unit,
    displaySpeaker: (Int) -> String,
    onSetPreferred: () -> Unit,
    onDeleteRun: () -> Unit
) {
    val speedLabel = if (run.totalProcessingMs > 0L && run.audioDurationMs > 0L) {
        val factor = run.audioDurationMs.toDouble() / run.totalProcessingMs.toDouble()
        String.format(Locale.US, "%.1fx realtime", factor)
    } else if (run.isLivePass) {
        "Live pass"
    } else {
        "—"
    }

    val wpm = if (run.speechDurationMs > 0L) {
        ((run.wordCount.toDouble() / (run.speechDurationMs / 60000.0))).roundToInt()
    } else 0

    Card(
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.45f)),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(onClick = onToggleExpand)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                    Icon(
                        Icons.Default.Analytics,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        "Run Stats • ${run.modelName}",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Text(
                    if (expanded) "Hide" else "Show",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary
                )
            }

            if (expanded) {
                Spacer(Modifier.height(10.dp))
                StatRow("Estimated Quality", "${run.estimatedConfidencePercent}%  •  $speedLabel")
                StatRow(
                    "Transcript Size",
                    "${run.wordCount} words  •  ${run.charCount} chars  •  ${run.segmentCount} turns ($wpm WPM)"
                )
                StatRow(
                    "Audio vs Empty Space",
                    "Speech ${RecordingService.formatDuration(run.speechDurationMs)} / ${RecordingService.formatDuration(run.audioDurationMs)}  •  ${run.silencePercent.roundToInt()}% silence"
                )
                StatRow("Speakers Detected", if (run.speakerCount > 0) "${run.speakerCount} speakers" else "Not diarized")

                if (run.speakerTalkTimeSummary.isNotBlank()) {
                    val parts = run.speakerTalkTimeSummary.split(",").mapNotNull { entry ->
                        val kv = entry.split(":")
                        if (kv.size == 2) {
                            val idx = kv[0].toIntOrNull() ?: return@mapNotNull null
                            val ms = kv[1].toLongOrNull() ?: return@mapNotNull null
                            val pct = if (run.speechDurationMs > 0L) ((ms * 100f) / run.speechDurationMs).roundToInt() else 0
                            "${displaySpeaker(idx)} ${pct}%"
                        } else null
                    }
                    if (parts.isNotEmpty()) {
                        StatRow("Speaker Share", parts.joinToString(" • "))
                    }
                }

                if (run.languagesBreakdown.isNotBlank()) {
                    StatRow("Languages / Scripts", run.languagesBreakdown)
                }

                if (!run.isLivePass && run.totalProcessingMs > 0L) {
                    HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))
                    StatRow(
                        "Stage Timings",
                        "Total ${formatMs(run.totalProcessingMs)}  (VAD ${formatMs(run.vadMs)} • Load ${formatMs(run.modelLoadMs)} • ASR ${formatMs(run.asrDecodeMs)} • Diarize ${formatMs(run.diarizationMs)})"
                    )
                }

                if (!isPreferred || canDelete) {
                    Spacer(Modifier.height(6.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (!isPreferred) {
                            TextButton(onClick = onSetPreferred) {
                                Icon(Icons.Default.Star, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Set Preferred")
                            }
                        }
                        if (canDelete) {
                            TextButton(onClick = onDeleteRun) {
                                Icon(Icons.Default.Delete, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Delete Run")
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun StatRow(label: String, value: String) {
    Column(modifier = Modifier.padding(vertical = 2.dp)) {
        Text(
            label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Text(
            value,
            style = MaterialTheme.typography.bodySmall,
            fontWeight = FontWeight.Medium
        )
    }
}

private fun formatMs(ms: Long): String {
    if (ms <= 0L) return "0s"
    return if (ms < 1000L) "${ms}ms" else String.format(Locale.US, "%.1fs", ms / 1000.0)
}

@Composable
private fun TranscriptSegmentCard(
    segment: TranscriptSegmentEntity,
    speakerName: String,
    onSpeakerClick: () -> Unit,
    onJumpToTime: () -> Unit
) {
    val accent = speakerColor(segment.speakerIndex)
    Card(
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f)),
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onJumpToTime)
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .clickable(onClick = onSpeakerClick)
                        .padding(vertical = 2.dp, horizontal = 4.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(10.dp)
                            .clip(CircleShape)
                            .background(accent)
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        speakerName,
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.Bold,
                        color = accent
                    )
                }
                Text(
                    RecordingService.formatDuration(segment.startMs),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Spacer(Modifier.height(6.dp))
            Text(
                segment.text,
                style = MaterialTheme.typography.bodyMedium
            )
        }
    }
}

private fun formatRunLanguageLabel(raw: String): String {
    if (raw.isBlank()) return "Auto"
    val normalized = raw.trim()
    return if (normalized.contains(",") || normalized.length <= 4) {
        AppSettings.formatLanguageSummary(normalized)
    } else {
        normalized
    }
}

private fun formatRunSpeakersLabel(run: TranscriptRunEntity): String {
    val detected = if (run.speakerCount > 0) "${run.speakerCount}" else "0"
    val requested = if (run.expectedSpeakersRequested > 0) {
        "asked ${run.expectedSpeakersRequested}"
    } else {
        "Auto"
    }
    return "$detected ($requested)"
}

private fun formatRunSummaryLine(run: TranscriptRunEntity): String {
    val lang = formatRunLanguageLabel(run.languageRequested)
    val spk = if (run.speakerCount > 0) {
        val req = if (run.expectedSpeakersRequested > 0) " (asked ${run.expectedSpeakersRequested})" else ""
        "${run.speakerCount} spk$req"
    } else if (run.expectedSpeakersRequested > 0) {
        "asked ${run.expectedSpeakersRequested} spk"
    } else {
        "Auto spk"
    }
    val prefix = if (run.isLivePass) "Live • " else ""
    return "$prefix$lang • $spk • ${run.wordCount} words"
}

private fun formatRunTimestamp(createdAtMs: Long): String {
    return SimpleDateFormat("MMM d, h:mm a", Locale.getDefault()).format(Date(createdAtMs))
}
