package com.scribelocal.app.ui.screens

import android.content.Intent
import android.media.MediaPlayer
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.scribelocal.app.ScribeLocalApp
import com.scribelocal.app.data.db.MeetingStatus
import com.scribelocal.app.data.db.SpeakerLabelEntity
import com.scribelocal.app.data.db.TranscriptSegmentEntity
import com.scribelocal.app.data.models.ModelCatalog
import com.scribelocal.app.data.models.ModelInstallState
import com.scribelocal.app.service.RecordingService
import com.scribelocal.app.service.TranscriptionService
import com.scribelocal.app.ui.theme.speakerColor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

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
    val segments by app.database.meetingDao().observeSegments(meetingId).collectAsState(initial = emptyList())
    val speakerLabels by app.database.meetingDao().observeSpeakerLabels(meetingId).collectAsState(initial = emptyList())
    val modelStates by app.modelManager.states.collectAsState()
    val settings by app.settingsRepository.settingsFlow.collectAsState(initial = null)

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
            mediaPlayer.setDataSource(path)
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

    // Dialog states
    var showRenameTitle by remember { mutableStateOf(false) }
    var editingSpeakerIndex by remember { mutableStateOf<Int?>(null) }
    var showRetranscribeDialog by remember { mutableStateOf(false) }

    fun shareTranscript() {
        val m = meeting ?: return
        val md = buildString {
            appendLine("# ${m.title}")
            appendLine()
            for (seg in segments) {
                val ts = RecordingService.formatDuration(seg.startMs)
                appendLine("**${displaySpeaker(seg.speakerIndex)}** ($ts)")
                appendLine(seg.text)
                appendLine()
            }
        }
        val shareIntent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, m.title)
            putExtra(Intent.EXTRA_TEXT, md)
        }
        context.startActivity(Intent.createChooser(shareIntent, "Export Meeting Transcript"))
    }

    Scaffold(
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
                        Icon(Icons.Default.Refresh, contentDescription = "Re-transcribe")
                    }
                    if (segments.isNotEmpty()) {
                        IconButton(onClick = { shareTranscript() }) {
                            Icon(Icons.Default.Share, contentDescription = "Export transcript")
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
                    item(key = "hint") {
                        Text(
                            "Tap a speaker name to rename them. Tap a message to jump audio to that timestamp.",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    items(segments, key = { it.id }) { seg ->
                        TranscriptSegmentCard(
                            segment = seg,
                            speakerName = displaySpeaker(seg.speakerIndex),
                            onSpeakerClick = {
                                if (seg.speakerIndex >= 0) editingSpeakerIndex = seg.speakerIndex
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
        var selectedLang by remember { mutableStateOf(settings?.transcriptionLanguage ?: "en") }

        AlertDialog(
            onDismissRequest = { showRetranscribeDialog = false },
            title = { Text("Transcribe Meeting") },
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
                            Spacer(Modifier.height(6.dp))
                            Text("Language", style = MaterialTheme.typography.labelLarge)
                            ModelCatalog.supportedLanguages.forEach { lang ->
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable { selectedLang = lang.code }
                                ) {
                                    RadioButton(
                                        selected = selectedLang == lang.code,
                                        onClick = { selectedLang = lang.code }
                                    )
                                    Text("${lang.displayName} (${lang.nativeName})")
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                if (installedAsr.isNotEmpty() && selectedModelId != null) {
                    TextButton(onClick = {
                        TranscriptionService.start(
                            context = context,
                            meetingId = meetingId,
                            overrideModelId = selectedModelId,
                            overrideLanguage = selectedLang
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
