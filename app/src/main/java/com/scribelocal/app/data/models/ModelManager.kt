package com.scribelocal.app.data.models

import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

sealed class ModelInstallState {
    data object NotInstalled : ModelInstallState()
    data class Downloading(val progress: Float, val statusText: String) : ModelInstallState()
    data class Installed(val sizeBytes: Long) : ModelInstallState()
    data class Error(val message: String) : ModelInstallState()
}

data class ResolvedTransducerFiles(
    val encoder: String,
    val decoder: String,
    val joiner: String,
    val tokens: String
)

data class ResolvedWhisperFiles(
    val encoder: String,
    val decoder: String,
    val tokens: String
)

data class ResolvedMoonshineFiles(
    val preprocessor: String,
    val encoder: String,
    val uncachedDecoder: String,
    val cachedDecoder: String,
    val tokens: String
)

class ModelManager(context: Context) {

    private val modelsRootDir = File(context.filesDir, "models").apply { mkdirs() }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val activeJobs = ConcurrentHashMap<String, Job>()

    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()

    private val _states = MutableStateFlow<Map<String, ModelInstallState>>(emptyMap())
    val states: StateFlow<Map<String, ModelInstallState>> = _states.asStateFlow()

    init {
        refreshAllStates()
    }

    fun modelDir(modelId: String): File = File(modelsRootDir, modelId)

    private fun readyMarker(modelId: String): File = File(modelDir(modelId), ".ready")

    fun isInstalled(modelId: String): Boolean = readyMarker(modelId).exists()

    fun refreshAllStates() {
        val current = _states.value.toMutableMap()
        for (spec in ModelCatalog.allModels) {
            if (activeJobs.containsKey(spec.id)) continue
            val dir = modelDir(spec.id)
            current[spec.id] = if (readyMarker(spec.id).exists()) {
                ModelInstallState.Installed(directorySize(dir))
            } else {
                ModelInstallState.NotInstalled
            }
        }
        _states.value = current
    }

    fun downloadModel(spec: ModelSpec) {
        if (activeJobs.containsKey(spec.id)) return
        val job = scope.launch {
            val targetDir = modelDir(spec.id)
            val tempDir = File(modelsRootDir, "${spec.id}.tmp")
            val tempArchive = File(modelsRootDir, "${spec.id}.download")
            try {
                updateState(spec.id, ModelInstallState.Downloading(0f, "Connecting…"))
                tempDir.deleteRecursively()
                tempDir.mkdirs()
                if (tempArchive.exists()) tempArchive.delete()

                val request = Request.Builder()
                    .url(spec.downloadUrl)
                    .header("User-Agent", "ScribeLocal-Android/1.0")
                    .build()

                httpClient.newCall(request).execute().use { response ->
                    if (!response.isSuccessful) {
                        throw IllegalStateException("HTTP ${response.code}: ${response.message}")
                    }
                    val body = response.body ?: throw IllegalStateException("Empty download response")
                    val totalBytes = body.contentLength()
                    val destFile = if (spec.format == DownloadFormat.SINGLE_ONNX) {
                        File(tempDir, spec.singleFileName ?: "${spec.id}.onnx")
                    } else {
                        tempArchive
                    }

                    body.byteStream().use { input ->
                        FileOutputStream(destFile).use { output ->
                            val buffer = ByteArray(64 * 1024)
                            var downloaded = 0L
                            var lastEmit = 0L
                            while (true) {
                                val read = input.read(buffer)
                                if (read == -1) break
                                output.write(buffer, 0, read)
                                downloaded += read
                                val now = System.currentTimeMillis()
                                if (now - lastEmit > 150) {
                                    lastEmit = now
                                    val frac = if (totalBytes > 0) {
                                        (downloaded.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f)
                                    } else {
                                        0f
                                    }
                                    val dlMb = downloaded / (1024 * 1024)
                                    val totMb = if (totalBytes > 0) totalBytes / (1024 * 1024) else spec.approxSizeMb.toLong()
                                    val progressCap = if (spec.format == DownloadFormat.TAR_BZ2) frac * 0.85f else frac
                                    updateState(
                                        spec.id,
                                        ModelInstallState.Downloading(
                                            progress = progressCap,
                                            statusText = "Downloading ${dlMb} / ${totMb} MB"
                                        )
                                    )
                                }
                            }
                        }
                    }
                }

                if (spec.format == DownloadFormat.TAR_BZ2) {
                    updateState(spec.id, ModelInstallState.Downloading(0.88f, "Extracting archive…"))
                    extractTarBz2(tempArchive, tempDir)
                    tempArchive.delete()
                }

                File(tempDir, ".ready").writeText("ok")
                targetDir.deleteRecursively()
                if (!tempDir.renameTo(targetDir)) {
                    tempDir.copyRecursively(targetDir, overwrite = true)
                    tempDir.deleteRecursively()
                }
                updateState(spec.id, ModelInstallState.Installed(directorySize(targetDir)))
            } catch (e: CancellationException) {
                tempDir.deleteRecursively()
                tempArchive.delete()
                updateState(spec.id, ModelInstallState.NotInstalled)
                throw e
            } catch (e: Exception) {
                tempDir.deleteRecursively()
                tempArchive.delete()
                updateState(spec.id, ModelInstallState.Error(e.message ?: "Download failed"))
            } finally {
                activeJobs.remove(spec.id)
            }
        }
        activeJobs[spec.id] = job
    }

    fun cancelDownload(modelId: String) {
        activeJobs.remove(modelId)?.cancel()
        updateState(modelId, ModelInstallState.NotInstalled)
    }

    fun deleteModel(modelId: String) {
        cancelDownload(modelId)
        modelDir(modelId).deleteRecursively()
        updateState(modelId, ModelInstallState.NotInstalled)
    }

    fun downloadEssentialPipelineModels() {
        listOf(
            ModelCatalog.VAD_MODEL_ID,
            ModelCatalog.DIARIZATION_SEG_MODEL_ID,
            ModelCatalog.DIARIZATION_EMB_MODEL_ID
        ).forEach { id ->
            val spec = ModelCatalog.findById(id) ?: return@forEach
            if (!isInstalled(id)) downloadModel(spec)
        }
    }

    fun isDiarizationReady(): Boolean =
        isInstalled(ModelCatalog.DIARIZATION_SEG_MODEL_ID) &&
            isInstalled(ModelCatalog.DIARIZATION_EMB_MODEL_ID)

    fun resolveVadModelPath(): String? {
        if (!isInstalled(ModelCatalog.VAD_MODEL_ID)) return null
        return findFirstFile(modelDir(ModelCatalog.VAD_MODEL_ID)) {
            it.name.endsWith(".onnx")
        }?.absolutePath
    }

    fun resolveDiarizationSegmentationPath(): String? {
        if (!isInstalled(ModelCatalog.DIARIZATION_SEG_MODEL_ID)) return null
        val dir = modelDir(ModelCatalog.DIARIZATION_SEG_MODEL_ID)
        return findFirstFile(dir) { it.name.contains("int8") && it.name.endsWith(".onnx") }?.absolutePath
            ?: findFirstFile(dir) { it.name.endsWith(".onnx") }?.absolutePath
    }

    fun resolveDiarizationEmbeddingPath(): String? {
        if (!isInstalled(ModelCatalog.DIARIZATION_EMB_MODEL_ID)) return null
        return findFirstFile(modelDir(ModelCatalog.DIARIZATION_EMB_MODEL_ID)) {
            it.name.endsWith(".onnx")
        }?.absolutePath
    }

    fun resolveTransducerFiles(modelId: String): ResolvedTransducerFiles? {
        if (!isInstalled(modelId)) return null
        val dir = modelDir(modelId)
        val encoder = findPreferredOnnx(dir, "encoder") ?: return null
        val decoder = findPreferredOnnx(dir, "decoder") ?: return null
        val joiner = findPreferredOnnx(dir, "joiner") ?: return null
        val tokens = findFirstFile(dir) { it.name.endsWith("tokens.txt") } ?: return null
        return ResolvedTransducerFiles(
            encoder = encoder.absolutePath,
            decoder = decoder.absolutePath,
            joiner = joiner.absolutePath,
            tokens = tokens.absolutePath
        )
    }

    fun resolveWhisperFiles(modelId: String): ResolvedWhisperFiles? {
        if (!isInstalled(modelId)) return null
        val dir = modelDir(modelId)
        val encoder = findPreferredOnnx(dir, "encoder") ?: return null
        val decoder = findPreferredOnnx(dir, "decoder") ?: return null
        val tokens = findFirstFile(dir) { it.name.endsWith("tokens.txt") } ?: return null
        return ResolvedWhisperFiles(
            encoder = encoder.absolutePath,
            decoder = decoder.absolutePath,
            tokens = tokens.absolutePath
        )
    }

    fun resolveMoonshineFiles(modelId: String): ResolvedMoonshineFiles? {
        if (!isInstalled(modelId)) return null
        val dir = modelDir(modelId)
        val preprocessor = findPreferredOnnx(dir, "preprocess") ?: return null
        val encoder = findPreferredOnnx(dir, "encode") ?: return null
        val uncached = findPreferredOnnx(dir, "uncached_decode") ?: return null
        val cached = findPreferredOnnx(dir, "cached_decode") ?: return null
        val tokens = findFirstFile(dir) { it.name.endsWith("tokens.txt") } ?: return null
        return ResolvedMoonshineFiles(
            preprocessor = preprocessor.absolutePath,
            encoder = encoder.absolutePath,
            uncachedDecoder = uncached.absolutePath,
            cachedDecoder = cached.absolutePath,
            tokens = tokens.absolutePath
        )
    }

    private fun findPreferredOnnx(dir: File, keyword: String): File? {
        val matches = dir.walkTopDown()
            .filter { it.isFile && it.name.endsWith(".onnx") && it.name.contains(keyword, ignoreCase = true) }
            .toList()
        return matches.firstOrNull { it.name.contains("int8", ignoreCase = true) }
            ?: matches.firstOrNull()
    }

    private fun findFirstFile(dir: File, predicate: (File) -> Boolean): File? {
        return dir.walkTopDown().firstOrNull { it.isFile && predicate(it) }
    }

    private fun extractTarBz2(archive: File, destDir: File) {
        val canonicalDest = destDir.canonicalPath
        FileInputStream(archive).use { fis ->
            BufferedInputStream(fis).use { bis ->
                BZip2CompressorInputStream(bis).use { bzis ->
                    TarArchiveInputStream(bzis).use { tis ->
                        var entry = tis.nextEntry
                        val buffer = ByteArray(64 * 1024)
                        while (entry != null) {
                            val outFile = File(destDir, entry.name)
                            if (!outFile.canonicalPath.startsWith(canonicalDest)) {
                                throw SecurityException("Blocked path traversal in archive: ${entry.name}")
                            }
                            if (entry.isDirectory) {
                                outFile.mkdirs()
                            } else {
                                outFile.parentFile?.mkdirs()
                                FileOutputStream(outFile).use { fos ->
                                    var len: Int
                                    while (tis.read(buffer).also { len = it } != -1) {
                                        fos.write(buffer, 0, len)
                                    }
                                }
                            }
                            entry = tis.nextEntry
                        }
                    }
                }
            }
        }
    }

    private fun directorySize(dir: File): Long {
        if (!dir.exists()) return 0L
        return dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
    }

    private fun updateState(modelId: String, state: ModelInstallState) {
        _states.update { it + (modelId to state) }
    }
}
