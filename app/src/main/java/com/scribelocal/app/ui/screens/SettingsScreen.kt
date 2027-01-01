package com.scribelocal.app.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.scribelocal.app.BuildConfig
import com.scribelocal.app.ScribeLocalApp
import com.scribelocal.app.data.models.ModelCatalog
import com.scribelocal.app.data.settings.AppSettings
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen() {
    val context = LocalContext.current
    val app = context.applicationContext as ScribeLocalApp
    val scope = rememberCoroutineScope()

    val settings by app.settingsRepository.settingsFlow.collectAsState(initial = AppSettings())
    val activeModel = ModelCatalog.findById(settings.activeAsrModelId)
    var showLicensesDialog by remember { mutableStateOf(false) }
    var showChangelogDialog by remember { mutableStateOf(false) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text("Settings", fontWeight = FontWeight.Bold)
                        Text(
                            "ScribeLocal v${BuildConfig.VERSION_NAME} (Build ${BuildConfig.VERSION_CODE})",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            )
        }
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentPadding = PaddingValues(16.dp, 8.dp, 16.dp, 32.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            item(key = "active_model") {
                Card(shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Text(
                            "Transcription Engine",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold
                        )
                        Spacer(Modifier.height(6.dp))
                        Text(
                            "Active Model: ${activeModel?.name ?: settings.activeAsrModelId}",
                            style = MaterialTheme.typography.bodyMedium
                        )
                        Text(
                            "Change or download additional models (Parakeet, Whisper, Moonshine) in the Models tab.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            item(key = "language_card") {
                val selectedLangs = settings.selectedLanguages
                val langChoices = ModelCatalog.supportedLanguages.filter { it.code != "auto" }
                Card(shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Text(
                            "Meeting Languages (Whisper Models)",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold
                        )
                        Spacer(Modifier.height(4.dp))
                        Text(
                            when (selectedLangs.size) {
                                0 -> "Unconstrained auto-detect across all 99 Whisper languages."
                                1 -> "Locked to ${AppSettings.formatLanguageSummary(settings.transcriptionLanguage)} — highest accuracy, no language-detection drift."
                                else -> "Constrained bilingual mode (${AppSettings.formatLanguageSummary(settings.transcriptionLanguage)}) — keeps Whisper inside your selected languages and blocks unrelated misdetections."
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(Modifier.height(10.dp))
                        @OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
                        androidx.compose.foundation.layout.FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            langChoices.forEach { lang ->
                                val selected = lang.code in selectedLangs
                                FilterChip(
                                    selected = selected,
                                    onClick = {
                                        val updated = if (selected) selectedLangs - lang.code else selectedLangs + lang.code
                                        scope.launch {
                                            app.settingsRepository.setSelectedLanguages(updated)
                                            val hasNonEnglish = updated.isEmpty() || updated.any { it != "en" }
                                            if (hasNonEnglish) {
                                                val tier = settings.effectiveMemoryTier
                                                val currentActive = ModelCatalog.findById(settings.activeAsrModelId)
                                                val triggerLang = updated.firstOrNull { it != "en" } ?: "auto"
                                                if (currentActive?.supportsLanguageSelection != true) {
                                                    app.settingsRepository.setActiveAsrModel(
                                                        ModelCatalog.defaultActiveModelIdForLanguage(triggerLang, tier)
                                                    )
                                                }
                                                app.modelManager.ensureRecommendedModelsForLanguage(triggerLang, tier)
                                            }
                                        }
                                    },
                                    leadingIcon = if (selected) {
                                        {
                                            androidx.compose.material3.Icon(
                                                androidx.compose.material.icons.Icons.Default.Check,
                                                contentDescription = null,
                                                modifier = Modifier.size(16.dp)
                                            )
                                        }
                                    } else null,
                                    label = { Text("${lang.displayName} (${lang.nativeName})") }
                                )
                            }
                            FilterChip(
                                selected = selectedLangs.isEmpty(),
                                onClick = {
                                    scope.launch {
                                        app.settingsRepository.setSelectedLanguages(emptyList())
                                        val tier = settings.effectiveMemoryTier
                                        app.modelManager.ensureRecommendedModelsForLanguage("auto", tier)
                                    }
                                },
                                leadingIcon = if (selectedLangs.isEmpty()) {
                                    {
                                        androidx.compose.material3.Icon(
                                            androidx.compose.material.icons.Icons.Default.Check,
                                            contentDescription = null,
                                            modifier = Modifier.size(16.dp)
                                        )
                                    }
                                } else null,
                                label = { Text("Auto (All)") }
                            )
                        }
                    }
                }
            }

            item(key = "memory_profile_card") {
                val ramGb = app.settingsRepository.detectedTotalRamBytes / (1024.0 * 1024.0 * 1024.0)
                val detectedTier = app.settingsRepository.detectedMemoryTier
                Card(shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Text(
                            "Device Memory & Default Models",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold
                        )
                        Spacer(Modifier.height(4.dp))
                        Text(
                            String.format(
                                java.util.Locale.US,
                                "Detected %.1f GB RAM (%s). Automatically picks and downloads the best models for your device.",
                                ramGb,
                                detectedTier.label
                            ),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(Modifier.height(8.dp))
                        val profiles = listOf(
                            "auto" to "Auto",
                            "low" to "Compact",
                            "standard" to "Balanced",
                            "high" to "High-Mem"
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            profiles.forEach { (key, label) ->
                                FilterChip(
                                    selected = settings.memoryProfile == key,
                                    onClick = {
                                        scope.launch {
                                            app.settingsRepository.setMemoryProfile(key)
                                            val newTier = ModelCatalog.DeviceMemoryTier.fromKey(key) ?: detectedTier
                                            val newDefault = ModelCatalog.defaultActiveModelIdForLanguage(
                                                settings.transcriptionLanguage,
                                                newTier
                                            )
                                            app.settingsRepository.setActiveAsrModel(newDefault)
                                            app.modelManager.ensureRecommendedModelsForLanguage(
                                                settings.transcriptionLanguage,
                                                newTier
                                            )
                                        }
                                    },
                                    label = { Text(label) }
                                )
                            }
                        }
                        Spacer(Modifier.height(6.dp))
                        TextButton(
                            onClick = {
                                scope.launch {
                                    app.settingsRepository.resetModelSettingsToDefaults()
                                    app.modelManager.clearAllUserRemoved()
                                    val fresh = app.settingsRepository.getSettings()
                                    app.modelManager.ensureRecommendedModelsForLanguage(
                                        fresh.transcriptionLanguage,
                                        fresh.effectiveMemoryTier
                                    )
                                }
                            }
                        ) {
                            Text("Reset Model Settings to Defaults")
                        }
                    }
                }
            }

            item(key = "diarization_card") {
                Card(shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    "Speaker Diarization",
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.SemiBold
                                )
                                Text(
                                    "Separate voices into Speaker 1, Speaker 2, etc. (Requires Pyannote + 3D-Speaker models).",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Switch(
                                checked = settings.enableDiarization,
                                onCheckedChange = { enabled ->
                                    scope.launch { app.settingsRepository.setEnableDiarization(enabled) }
                                }
                            )
                        }

                        if (settings.enableDiarization) {
                            Spacer(Modifier.height(12.dp))
                            Text(
                                "Expected Speakers: ${if (settings.expectedSpeakers == 0) "Auto-detect" else "${settings.expectedSpeakers} speakers"}",
                                style = MaterialTheme.typography.labelLarge
                            )
                            Spacer(Modifier.height(6.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                listOf(0, 2, 3, 4, 5).forEach { count ->
                                    FilterChip(
                                        selected = settings.expectedSpeakers == count,
                                        onClick = {
                                            scope.launch { app.settingsRepository.setExpectedSpeakers(count) }
                                        },
                                        label = { Text(if (count == 0) "Auto" else "$count") }
                                    )
                                }
                            }
                        }
                    }
                }
            }

            item(key = "behavior_card") {
                Card(shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    "Live On-Screen Transcript",
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.SemiBold
                                )
                                Text(
                                    "Show live captions inside ScribeLocal while recording a meeting.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Switch(
                                checked = settings.enableLiveTranscript,
                                onCheckedChange = { enabled ->
                                    scope.launch { app.settingsRepository.setEnableLiveTranscript(enabled) }
                                }
                            )
                        }

                        HorizontalDivider(modifier = Modifier.padding(vertical = 12.dp))

                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    "Auto-Transcribe & Diarize After Stopping",
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.SemiBold
                                )
                                Text(
                                    "Automatically run full speaker diarization when you stop recording.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Switch(
                                checked = settings.autoTranscribeAfterRecording,
                                onCheckedChange = { enabled ->
                                    scope.launch { app.settingsRepository.setAutoTranscribe(enabled) }
                                }
                            )
                        }

                        HorizontalDivider(modifier = Modifier.padding(vertical = 12.dp))

                        Text(
                            "CPU Threads for On-Device Inference: ${settings.numThreads}",
                            style = MaterialTheme.typography.labelLarge
                        )
                        Text(
                            "Lower values keep the phone cooler during multi-hour meeting transcription.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Slider(
                            value = settings.numThreads.toFloat(),
                            onValueChange = { value ->
                                scope.launch { app.settingsRepository.setNumThreads(value.toInt()) }
                            },
                            valueRange = 1f..8f,
                            steps = 6
                        )

                        HorizontalDivider(modifier = Modifier.padding(vertical = 12.dp))

                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    "Advanced Stats & Multi-Model Compare",
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.SemiBold
                                )
                                Text(
                                    "Experimental: Keep multiple model transcripts per meeting and view stage timings, silence %, languages, and confidence stats.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Switch(
                                checked = settings.enableAdvancedStats,
                                onCheckedChange = { enabled ->
                                    scope.launch { app.settingsRepository.setEnableAdvancedStats(enabled) }
                                }
                            )
                        }
                    }
                }
            }

            item(key = "about_card") {
                Card(shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Text(
                            "About ScribeLocal",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold
                        )
                        Spacer(Modifier.height(4.dp))
                        Text(
                            "Version ${BuildConfig.VERSION_NAME} (Build ${BuildConfig.VERSION_CODE}) • 100% On-Device. Zero telemetry. Audio and transcripts never leave your phone.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(Modifier.height(8.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            TextButton(onClick = { showChangelogDialog = true }) {
                                Text("What's New / Changelog")
                            }
                            TextButton(onClick = { showLicensesDialog = true }) {
                                Text("Licenses")
                            }
                        }
                    }
                }
            }
        }
    }

    if (showChangelogDialog) {
        AlertDialog(
            onDismissRequest = { showChangelogDialog = false },
            title = { Text("Changelog (v${BuildConfig.VERSION_NAME})") },
            text = {
                androidx.compose.foundation.layout.Box(
                    modifier = Modifier.verticalScroll(androidx.compose.foundation.rememberScrollState())
                ) {
                    Text(
                        """
                        v1.7.0
                        • Tap any speaker badge in a transcript to reassign that turn to another speaker, create a new speaker, or rename a speaker everywhere.
                        • Simplified Multiple Runs UI: clean run summary bar + Transcript Runs sheet showing model, languages, and speaker settings side-by-side (with one-tap switch, Set Preferred, and Delete).
                        • Fixed empty top spacing caused by duplicate status bar insets across screens.
                        • More discoverable "Import Audio" button right alongside "Record" on the Meetings screen.
                        • Full-height scrollable live transcription while recording, with smart auto-scroll that respects manual scrolling + a "Latest ↓" jump button.
                        • Checkmarked multi-select language chips in Settings to restrict Whisper transcription to your commonly used languages.

                        v1.6.0
                        • ScribeLocal now appears in Android's Share Sheet for audio files — share any recording directly to ScribeLocal to import & transcribe.
                        • Multi-language selection (e.g. English + Telugu) with constrained Whisper decoding to stop misdetections into unrelated languages.
                        • Quick Languages + Expected Speakers picker right on the Meetings screen and in the Re-transcribe dialog.

                        v1.5.1
                        • Added "Fix Speakers" button on Meeting Detail and Expected Speakers picker in Re-transcribe so you can correct the speaker count and re-diarize any meeting to fit the exact number of speakers.

                        v1.5.0
                        • Automatic background model downloads based on detected device RAM and selected language—no setup prompts required.
                        • Added Device Memory profile in Settings (Auto / Compact / Balanced / High-Memory) so defaults adapt to phone RAM and can be overridden anytime.
                        • Polished Share Meeting bottom sheet (Share Transcript, Copy Transcript, Share Audio .wav) with proper Android Sharesheet titles & file previews.

                        v1.4.0
                        • Critical fix: Prevented Room ON DELETE CASCADE from wiping saved transcripts and speaker labels when updating meeting status.
                        • Diarization-first turn-guided transcription: multi-speaker conversations now preserve individual speaker turns instead of collapsing into Speaker 1.
                        • Faster, battery-friendly live captions: rolling ~2.5s in-progress captions, auto-selection of Moonshine Base / Whisper Base for live preview when installed, and 2-thread live cap.
                        • Priority-aware background polish: starting a new meeting immediately pauses background transcription to give the live recording 100% CPU/RAM, then resumes at full speed in gaps between meetings.
                        • Streaming per-window audio reads (<2 MB peak audio RAM) and 20-min diarization slices for 1–3 hour meetings; fixed Moonshine cached_decode resolution and Whisper 30s chunk cap.

                        v1.3.0
                        • Recordings are now saved directly in public Recordings/ScribeLocal/ (accessible in any Android file manager, no private duplicate).
                        • Added Share Audio (.wav) button on the Meeting Detail screen alongside Share Transcript.

                        v1.2.1
                        • Visible app version in Meetings and Settings top bars.
                        • Added in-app What's New / Changelog viewer in Settings.

                        v1.2.0
                        • Import any audio file (WAV, M4A, MP3, OGG, AAC, FLAC) from your phone for offline transcription & diarization.
                        • Feature-flagged "Advanced Stats & Multi-Model Compare" in Settings: keep multiple model transcripts per meeting and view stage timings, RTF speed, silence %, speaker share, detected languages/scripts, and estimated quality.

                        v1.1.1
                        • In-app live on-screen transcripts during recording with live 3D-Speaker voice tracking & fullscreen expand view.
                        • Fixed post-meeting transcription status race condition, Parakeet TDT 128-dim mel config, and Silero VAD quiet-room fallback.

                        v1.0.1
                        • Switched to direct Hugging Face INT8 ONNX downloads (zero archive extraction, smaller downloads).
                        • Added 8 MB multi-part chunked downloads with Pause, Resume, and auto-retry.

                        v1.0.0
                        • Initial release: background foreground-service meeting recording, runtime model manager (Parakeet, Whisper, Moonshine for English, Hindi, Telugu, Sanskrit), Silero VAD, and Pyannote + 3D-Speaker diarization.
                        """.trimIndent(),
                        style = MaterialTheme.typography.bodySmall
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = { showChangelogDialog = false }) { Text("Close") }
            }
        )
    }

    if (showLicensesDialog) {
        AlertDialog(
            onDismissRequest = { showLicensesDialog = false },
            title = { Text("Open-Source Attributions") },
            text = {
                Text(
                    """
                    • sherpa-onnx (Next-gen Kaldi) — Apache License 2.0
                    • NVIDIA Parakeet TDT 0.6B v2 & v3 — CC-BY-4.0 (Attribution: NVIDIA Corporation)
                    • OpenAI Whisper (Turbo, Small, Base) — MIT License
                    • Moonshine Base English — MIT License
                    • Silero VAD — MIT License
                    • Pyannote Segmentation 3.0 — MIT License
                    • 3D-Speaker ERes2Net — Apache License 2.0
                    • OkHttp — Apache License 2.0
                    """.trimIndent(),
                    style = MaterialTheme.typography.bodySmall
                )
            },
            confirmButton = {
                TextButton(onClick = { showLicensesDialog = false }) { Text("Close") }
            }
        )
    }
}
