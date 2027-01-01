package com.scribelocal.app.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.scribelocal.app.ScribeLocalApp
import com.scribelocal.app.data.models.ModelCatalog
import com.scribelocal.app.data.models.ModelCategory
import com.scribelocal.app.data.models.ModelInstallState
import com.scribelocal.app.data.models.ModelSpec
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ModelsScreen() {
    val context = LocalContext.current
    val app = context.applicationContext as ScribeLocalApp
    val scope = rememberCoroutineScope()

    val modelStates by app.modelManager.states.collectAsState()
    val settings by app.settingsRepository.settingsFlow.collectAsState(initial = null)

    val englishModels = ModelCatalog.allModels.filter { it.category == ModelCategory.ASR_ENGLISH }
    val multilingualModels = ModelCatalog.allModels.filter { it.category == ModelCategory.ASR_MULTILINGUAL_INDIC }
    val pipelineModels = ModelCatalog.allModels.filter {
        it.category == ModelCategory.PIPELINE_VAD || it.category == ModelCategory.PIPELINE_DIARIZATION
    }

    val essentialsInstalled = pipelineModels.all { modelStates[it.id] is ModelInstallState.Installed }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text("On-Device Models", fontWeight = FontWeight.Bold)
                        Text(
                            "Hugging Face • Chunked & Resumable • 100% Local",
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
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            if (!essentialsInstalled) {
                item(key = "essentials_cta") {
                    Card(
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer),
                        shape = RoundedCornerShape(16.dp)
                    ) {
                        Column(modifier = Modifier.padding(16.dp)) {
                            Text(
                                "Recommended: VAD + Speaker Diarization Pack (~29 MB)",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold
                            )
                            Spacer(Modifier.height(4.dp))
                            Text(
                                "Downloads Silero VAD (for long meetings) + Pyannote Segmentation 3.0 + 3D-Speaker ERes2Net (to separate speakers).",
                                style = MaterialTheme.typography.bodySmall
                            )
                            Spacer(Modifier.height(10.dp))
                            Button(onClick = { app.modelManager.downloadEssentialPipelineModels() }) {
                                Icon(Icons.Default.Download, contentDescription = null)
                                Spacer(Modifier.width(6.dp))
                                Text("Download Pipeline Pack")
                            }
                        }
                    }
                }
            }

            item(key = "hdr_english") {
                SectionHeader("English (Primary • Highest Accuracy)")
            }
            items(englishModels, key = { it.id }) { spec ->
                ModelCard(
                    spec = spec,
                    state = modelStates[spec.id] ?: ModelInstallState.NotInstalled,
                    isActive = settings?.activeAsrModelId == spec.id,
                    isAsr = true,
                    onDownload = { app.modelManager.downloadModel(spec) },
                    onPause = { app.modelManager.pauseDownload(spec.id) },
                    onCancel = { app.modelManager.cancelDownload(spec.id) },
                    onDelete = { app.modelManager.deleteModel(spec.id) },
                    onSelectActive = {
                        scope.launch { app.settingsRepository.setActiveAsrModel(spec.id) }
                    }
                )
            }

            item(key = "hdr_indic") {
                SectionHeader("Multilingual & Indian Languages (Hindi, Telugu, Sanskrit)")
            }
            items(multilingualModels, key = { it.id }) { spec ->
                ModelCard(
                    spec = spec,
                    state = modelStates[spec.id] ?: ModelInstallState.NotInstalled,
                    isActive = settings?.activeAsrModelId == spec.id,
                    isAsr = true,
                    onDownload = { app.modelManager.downloadModel(spec) },
                    onPause = { app.modelManager.pauseDownload(spec.id) },
                    onCancel = { app.modelManager.cancelDownload(spec.id) },
                    onDelete = { app.modelManager.deleteModel(spec.id) },
                    onSelectActive = {
                        scope.launch { app.settingsRepository.setActiveAsrModel(spec.id) }
                    }
                )
            }

            item(key = "hdr_pipeline") {
                SectionHeader("Voice Activity Detection & Speaker Diarization")
            }
            items(pipelineModels, key = { it.id }) { spec ->
                ModelCard(
                    spec = spec,
                    state = modelStates[spec.id] ?: ModelInstallState.NotInstalled,
                    isActive = false,
                    isAsr = false,
                    onDownload = { app.modelManager.downloadModel(spec) },
                    onPause = { app.modelManager.pauseDownload(spec.id) },
                    onCancel = { app.modelManager.cancelDownload(spec.id) },
                    onDelete = { app.modelManager.deleteModel(spec.id) },
                    onSelectActive = {}
                )
            }
        }
    }
}

@Composable
private fun SectionHeader(title: String) {
    Text(
        text = title,
        style = MaterialTheme.typography.titleSmall,
        fontWeight = FontWeight.Bold,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(top = 8.dp, bottom = 2.dp)
    )
}

@Composable
private fun ModelCard(
    spec: ModelSpec,
    state: ModelInstallState,
    isActive: Boolean,
    isAsr: Boolean,
    onDownload: () -> Unit,
    onPause: () -> Unit,
    onCancel: () -> Unit,
    onDelete: () -> Unit,
    onSelectActive: () -> Unit
) {
    Card(
        shape = RoundedCornerShape(16.dp),
        colors = if (isActive) {
            CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f))
        } else {
            CardDefaults.cardColors()
        },
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        spec.name,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        spec.subtitle,
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
                if (isActive && state is ModelInstallState.Installed) {
                    Icon(
                        Icons.Default.CheckCircle,
                        contentDescription = "Active model",
                        tint = MaterialTheme.colorScheme.primary
                    )
                }
            }

            Spacer(Modifier.height(6.dp))
            Text(
                spec.description,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                AssistChip(onClick = {}, label = { Text("~${spec.approxSizeMb} MB") })
                AssistChip(onClick = {}, label = { Text(spec.license) })
            }

            Spacer(Modifier.height(10.dp))
            when (state) {
                is ModelInstallState.NotInstalled -> {
                    Button(onClick = onDownload) {
                        Icon(Icons.Default.Download, contentDescription = null)
                        Spacer(Modifier.width(6.dp))
                        Text("Download")
                    }
                }
                is ModelInstallState.Downloading -> {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                state.statusText,
                                style = MaterialTheme.typography.labelMedium
                            )
                            Spacer(Modifier.height(4.dp))
                            LinearProgressIndicator(
                                progress = { state.progress.coerceIn(0f, 1f) },
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                        IconButton(onClick = onPause) {
                            Icon(Icons.Default.Pause, contentDescription = "Pause download")
                        }
                        IconButton(onClick = onCancel) {
                            Icon(Icons.Default.Close, contentDescription = "Cancel and discard")
                        }
                    }
                }
                is ModelInstallState.Paused -> {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        Text(
                            state.statusText,
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(Modifier.height(4.dp))
                        LinearProgressIndicator(
                            progress = { state.progress.coerceIn(0f, 1f) },
                            modifier = Modifier.fillMaxWidth()
                        )
                        Spacer(Modifier.height(8.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            Button(onClick = onDownload) {
                                Icon(Icons.Default.PlayArrow, contentDescription = null)
                                Spacer(Modifier.width(4.dp))
                                Text("Resume")
                            }
                            OutlinedButton(onClick = onCancel) {
                                Text("Discard")
                            }
                        }
                    }
                }
                is ModelInstallState.Installed -> {
                    val sizeMb = (state.sizeBytes / (1024 * 1024)).coerceAtLeast(1)
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        if (isAsr) {
                            if (isActive) {
                                FilledTonalButton(onClick = {}, enabled = false) {
                                    Text("Active (${sizeMb} MB)")
                                }
                            } else {
                                Button(onClick = onSelectActive) {
                                    Text("Set Active")
                                }
                            }
                        } else {
                            Text(
                                "Installed (${sizeMb} MB)",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                        OutlinedButton(onClick = onDelete) {
                            Icon(Icons.Default.Delete, contentDescription = null)
                            Spacer(Modifier.width(4.dp))
                            Text("Remove")
                        }
                    }
                }
                is ModelInstallState.Error -> {
                    Text(
                        "Error: ${state.message}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error
                    )
                    Spacer(Modifier.height(6.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Button(onClick = onDownload) {
                            Icon(Icons.Default.PlayArrow, contentDescription = null)
                            Spacer(Modifier.width(4.dp))
                            Text(if (state.canResume) "Resume Download" else "Retry Download")
                        }
                        if (state.canResume) {
                            OutlinedButton(onClick = onCancel) {
                                Text("Discard")
                            }
                        }
                    }
                }
            }
        }
    }
}
