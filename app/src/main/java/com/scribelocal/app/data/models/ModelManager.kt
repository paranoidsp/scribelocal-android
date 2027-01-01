package com.scribelocal.app.data.models

import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

sealed class ModelInstallState {
    data object NotInstalled : ModelInstallState()
    data class Downloading(val progress: Float, val statusText: String) : ModelInstallState()
    data class Paused(val progress: Float, val statusText: String) : ModelInstallState()
    data class Installed(val sizeBytes: Long) : ModelInstallState()
    data class Error(val message: String, val canResume: Boolean = false) : ModelInstallState()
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

private data class RemoteFileInfo(
    val contentLength: Long,
    val supportsRanges: Boolean
)

class ModelManager(context: Context) {

    companion object {
        // 8 MB verified chunks — like rsync --partial / segmented downloads
        private const val CHUNK_SIZE_BYTES = 8L * 1024L * 1024L
        private const val CHUNKED_THRESHOLD_BYTES = 16L * 1024L * 1024L
        private const val PARALLEL_CHUNKS = 2
        private const val MAX_CHUNK_RETRIES = 4
    }

    private val modelsRootDir = File(context.filesDir, "models").apply { mkdirs() }
    private val prefs = context.getSharedPreferences("scribelocal_model_prefs", Context.MODE_PRIVATE)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val activeJobs = ConcurrentHashMap<String, Job>()
    private val pausedByUser = ConcurrentHashMap<String, Boolean>()
    private var autoDownloadJob: Job? = null

    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()

    private val _states = MutableStateFlow<Map<String, ModelInstallState>>(emptyMap())
    val states: StateFlow<Map<String, ModelInstallState>> = _states.asStateFlow()

    init {
        refreshAllStates()
    }

    fun modelDir(modelId: String): File = File(modelsRootDir, modelId)

    private fun tempDir(modelId: String): File = File(modelsRootDir, "$modelId.tmp")

    private fun readyMarker(modelId: String): File = File(modelDir(modelId), ".ready")

    fun isInstalled(modelId: String): Boolean = readyMarker(modelId).exists()

    fun refreshAllStates() {
        val current = _states.value.toMutableMap()
        for (spec in ModelCatalog.allModels) {
            if (activeJobs.containsKey(spec.id)) continue
            val dir = modelDir(spec.id)
            val tmp = tempDir(spec.id)
            current[spec.id] = when {
                readyMarker(spec.id).exists() -> ModelInstallState.Installed(directorySize(dir))
                hasPartialProgress(spec, tmp) -> {
                    val savedBytes = computeSavedBytes(spec, tmp)
                    val totalBytes = (spec.approxSizeMb.toLong() * 1024L * 1024L).coerceAtLeast(savedBytes + 1L)
                    val frac = (savedBytes.toFloat() / totalBytes.toFloat()).coerceIn(0.01f, 0.99f)
                    val dlMb = savedBytes / (1024 * 1024)
                    ModelInstallState.Paused(frac, "Paused • $dlMb / ${spec.approxSizeMb} MB saved")
                }
                else -> ModelInstallState.NotInstalled
            }
        }
        _states.value = current
    }

    fun downloadModel(spec: ModelSpec) {
        if (activeJobs.containsKey(spec.id)) return
        pausedByUser.remove(spec.id)
        clearUserRemoved(spec.id)

        val job = scope.launch {
            val targetDir = modelDir(spec.id)
            val tmp = tempDir(spec.id).apply { mkdirs() }
            try {
                val initialSaved = computeSavedBytes(spec, tmp)
                val approxTotalBytes = (spec.approxSizeMb.toLong() * 1024L * 1024L).coerceAtLeast(1L)
                val startFrac = (initialSaved.toFloat() / approxTotalBytes.toFloat()).coerceIn(0f, 0.99f)
                updateState(
                    spec.id,
                    ModelInstallState.Downloading(
                        startFrac,
                        if (initialSaved > 0L) "Resuming from ${initialSaved / (1024 * 1024)} MB…" else "Connecting to Hugging Face…"
                    )
                )

                var completedFilesBytes = 0L
                val totalFiles = spec.files.size

                for ((index, fileSpec) in spec.files.withIndex()) {
                    val destFile = File(tmp, fileSpec.fileName)
                    if (destFile.exists() && destFile.length() > 0L) {
                        completedFilesBytes += destFile.length()
                        continue
                    }

                    val partFile = File(tmp, "${fileSpec.fileName}.part")
                    val metaFile = File(tmp, "${fileSpec.fileName}.chunks")

                    val remoteInfo = probeRemoteFile(fileSpec.url)
                    if (remoteInfo.supportsRanges && remoteInfo.contentLength >= CHUNKED_THRESHOLD_BYTES) {
                        downloadChunkedFile(
                            url = fileSpec.url,
                            partFile = partFile,
                            metaFile = metaFile,
                            destFile = destFile,
                            totalFileBytes = remoteInfo.contentLength,
                            fileIndex = index + 1,
                            totalFiles = totalFiles,
                            spec = spec,
                            completedBeforeBytes = completedFilesBytes,
                            approxTotalBytes = approxTotalBytes
                        )
                    } else {
                        downloadSingleStreamWithResume(
                            url = fileSpec.url,
                            partFile = partFile,
                            destFile = destFile,
                            fileIndex = index + 1,
                            totalFiles = totalFiles,
                            spec = spec,
                            completedBeforeBytes = completedFilesBytes,
                            approxTotalBytes = approxTotalBytes
                        )
                    }
                    metaFile.delete()
                    completedFilesBytes += destFile.length()
                }

                File(tmp, ".ready").writeText("ok")
                targetDir.deleteRecursively()
                if (!tmp.renameTo(targetDir)) {
                    tmp.copyRecursively(targetDir, overwrite = true)
                    tmp.deleteRecursively()
                }
                updateState(spec.id, ModelInstallState.Installed(directorySize(targetDir)))
            } catch (e: CancellationException) {
                if (pausedByUser.remove(spec.id) == true) {
                    val saved = computeSavedBytes(spec, tmp)
                    val total = (spec.approxSizeMb.toLong() * 1024L * 1024L).coerceAtLeast(saved + 1L)
                    val frac = (saved.toFloat() / total.toFloat()).coerceIn(0f, 0.99f)
                    updateState(
                        spec.id,
                        ModelInstallState.Paused(frac, "Paused • ${saved / (1024 * 1024)} / ${spec.approxSizeMb} MB saved")
                    )
                } else {
                    tmp.deleteRecursively()
                    updateState(spec.id, ModelInstallState.NotInstalled)
                }
                throw e
            } catch (e: Exception) {
                val hasSaved = hasPartialProgress(spec, tmp)
                updateState(
                    spec.id,
                    ModelInstallState.Error(
                        message = e.message ?: "Download failed",
                        canResume = hasSaved
                    )
                )
            } finally {
                activeJobs.remove(spec.id)
            }
        }
        activeJobs[spec.id] = job
    }

    fun pauseDownload(modelId: String) {
        if (!activeJobs.containsKey(modelId)) return
        pausedByUser[modelId] = true
        activeJobs.remove(modelId)?.cancel()
    }

    fun cancelDownload(modelId: String) {
        pausedByUser.remove(modelId)
        markUserRemoved(modelId)
        activeJobs.remove(modelId)?.cancel()
        tempDir(modelId).deleteRecursively()
        updateState(modelId, ModelInstallState.NotInstalled)
    }

    fun deleteModel(modelId: String) {
        cancelDownload(modelId)
        modelDir(modelId).deleteRecursively()
        updateState(modelId, ModelInstallState.NotInstalled)
    }

    private fun isUserRemoved(modelId: String): Boolean =
        prefs.getBoolean("removed_$modelId", false)

    private fun markUserRemoved(modelId: String) {
        prefs.edit().putBoolean("removed_$modelId", true).apply()
    }

    private fun clearUserRemoved(modelId: String) {
        prefs.edit().remove("removed_$modelId").apply()
    }

    fun clearAllUserRemoved() {
        prefs.edit().clear().apply()
        pausedByUser.clear()
    }

    /**
     * Automatically downloads the recommended default models for [languageCode] sequentially
     * in the background without prompting the user. Skips models already installed or
     * explicitly removed/paused by the user.
     */
    fun ensureRecommendedModelsForLanguage(
        languageCode: String,
        tier: ModelCatalog.DeviceMemoryTier = ModelCatalog.DeviceMemoryTier.STANDARD
    ) {
        val desiredIds = ModelCatalog.recommendedModelIdsForLanguage(languageCode, tier)
        val pendingSpecs = desiredIds
            .mapNotNull { ModelCatalog.findById(it) }
            .filter { spec ->
                !isInstalled(spec.id) &&
                    !isUserRemoved(spec.id) &&
                    pausedByUser[spec.id] != true
            }
        if (pendingSpecs.isEmpty()) return

        autoDownloadJob?.cancel()
        autoDownloadJob = scope.launch {
            for (spec in pendingSpecs) {
                if (isInstalled(spec.id) || isUserRemoved(spec.id) || pausedByUser[spec.id] == true) {
                    continue
                }
                downloadModel(spec)
                activeJobs[spec.id]?.join()
            }
        }
    }

    private fun probeRemoteFile(url: String): RemoteFileInfo {
        val headReq = Request.Builder()
            .url(url)
            .head()
            .header("User-Agent", "ScribeLocal-Android/1.0.1")
            .build()
        return runCatching {
            httpClient.newCall(headReq).execute().use { resp ->
                if (!resp.isSuccessful) return@use RemoteFileInfo(-1L, false)
                val len = resp.header("Content-Length")?.toLongOrNull() ?: -1L
                val acceptRanges = resp.header("Accept-Ranges")
                val supports = acceptRanges.equals("bytes", ignoreCase = true) && len > 0L
                RemoteFileInfo(len, supports)
            }
        }.getOrDefault(RemoteFileInfo(-1L, false))
    }

    /**
     * Splits a large file into verified 8 MB chunks, downloads up to 2 chunks concurrently
     * via HTTP Range requests, and persists a chunk completion bitmap (.chunks) after every
     * verified chunk so pause/resume or network drops never re-download completed parts.
     */
    private suspend fun downloadChunkedFile(
        url: String,
        partFile: File,
        metaFile: File,
        destFile: File,
        totalFileBytes: Long,
        fileIndex: Int,
        totalFiles: Int,
        spec: ModelSpec,
        completedBeforeBytes: Long,
        approxTotalBytes: Long
    ) {
        val numChunks = ((totalFileBytes + CHUNK_SIZE_BYTES - 1L) / CHUNK_SIZE_BYTES).toInt()
        val chunkDone = loadChunkBitmap(metaFile, numChunks, totalFileBytes)

        // Pre-allocate or validate partFile size
        if (!partFile.exists() || partFile.length() != totalFileBytes) {
            RandomAccessFile(partFile, "rw").use { raf ->
                raf.setLength(totalFileBytes)
            }
            // If file size changed, reset bitmap
            chunkDone.fill(false)
            saveChunkBitmap(metaFile, totalFileBytes, chunkDone)
        }

        val initialCompletedInFile = (0 until numChunks).sumOf { idx ->
            if (chunkDone[idx]) chunkLength(idx, totalFileBytes) else 0L
        }
        val downloadedInFile = AtomicLong(initialCompletedInFile)
        val metaLock = Any()
        val lastEmitMs = AtomicLong(0L)
        val semaphore = Semaphore(PARALLEL_CHUNKS)

        fun emitProgress(statusOverride: String? = null) {
            val now = System.currentTimeMillis()
            if (statusOverride == null && now - lastEmitMs.get() < 150L) return
            lastEmitMs.set(now)
            val overall = completedBeforeBytes + downloadedInFile.get()
            val denom = maxOf(approxTotalBytes, overall + 1L)
            val frac = (overall.toFloat() / denom.toFloat()).coerceIn(0f, 0.99f)
            val dlMb = overall / (1024 * 1024)
            val totMb = maxOf(spec.approxSizeMb.toLong(), dlMb)
            val doneChunks = synchronized(metaLock) { chunkDone.count { it } }
            val text = statusOverride ?: if (totalFiles > 1) {
                "Downloading $dlMb / $totMb MB • Part $doneChunks/$numChunks (file $fileIndex/$totalFiles)"
            } else {
                "Downloading $dlMb / $totMb MB • Part $doneChunks/$numChunks"
            }
            updateState(spec.id, ModelInstallState.Downloading(frac, text))
        }

        emitProgress()

        val pendingIndices = (0 until numChunks).filter { !chunkDone[it] }

        coroutineScope {
            pendingIndices.map { chunkIdx ->
                async(Dispatchers.IO) {
                    semaphore.withPermit {
                        val start = chunkIdx * CHUNK_SIZE_BYTES
                        val expectedLen = chunkLength(chunkIdx, totalFileBytes)
                        val end = start + expectedLen - 1L

                        var lastErr: Exception? = null
                        var succeeded = false

                        for (attempt in 1..MAX_CHUNK_RETRIES) {
                            var writtenThisAttempt = 0L
                            try {
                                val req = Request.Builder()
                                    .url(url)
                                    .header("User-Agent", "ScribeLocal-Android/1.0.1")
                                    .header("Range", "bytes=$start-$end")
                                    .build()

                                httpClient.newCall(req).execute().use { resp ->
                                    if (resp.code != 206 && resp.code != 200) {
                                        throw IOException("HTTP ${resp.code}: ${resp.message}")
                                    }
                                    val body = resp.body ?: throw IOException("Empty chunk body")
                                    body.byteStream().use { input ->
                                        RandomAccessFile(partFile, "rw").use { raf ->
                                            raf.seek(start)
                                            val buf = ByteArray(64 * 1024)
                                            while (writtenThisAttempt < expectedLen) {
                                                val toRead = minOf(buf.size.toLong(), expectedLen - writtenThisAttempt).toInt()
                                                val read = input.read(buf, 0, toRead)
                                                if (read == -1) break
                                                raf.write(buf, 0, read)
                                                writtenThisAttempt += read
                                                downloadedInFile.addAndGet(read.toLong())
                                                emitProgress()
                                            }
                                        }
                                    }
                                }

                                if (writtenThisAttempt != expectedLen) {
                                    throw IOException("Short chunk ($writtenThisAttempt / $expectedLen bytes)")
                                }

                                synchronized(metaLock) {
                                    chunkDone[chunkIdx] = true
                                    saveChunkBitmap(metaFile, totalFileBytes, chunkDone)
                                }
                                emitProgress()
                                succeeded = true
                                break
                            } catch (e: CancellationException) {
                                downloadedInFile.addAndGet(-writtenThisAttempt)
                                throw e
                            } catch (e: Exception) {
                                downloadedInFile.addAndGet(-writtenThisAttempt)
                                lastErr = e
                                if (attempt < MAX_CHUNK_RETRIES) {
                                    val waitSec = attempt * 2
                                    emitProgress("Retrying part ${chunkIdx + 1}/$numChunks ($attempt/$MAX_CHUNK_RETRIES) in ${waitSec}s…")
                                    delay(waitSec * 1000L)
                                }
                            }
                        }

                        if (!succeeded) {
                            throw lastErr ?: IOException("Chunk $chunkIdx failed")
                        }
                    }
                }
            }.awaitAll()
        }

        if (destFile.exists()) destFile.delete()
        if (!partFile.renameTo(destFile)) {
            partFile.copyTo(destFile, overwrite = true)
            partFile.delete()
        }
    }

    private suspend fun downloadSingleStreamWithResume(
        url: String,
        partFile: File,
        destFile: File,
        fileIndex: Int,
        totalFiles: Int,
        spec: ModelSpec,
        completedBeforeBytes: Long,
        approxTotalBytes: Long
    ) {
        var lastError: Exception? = null
        for (attempt in 1..MAX_CHUNK_RETRIES) {
            try {
                val existingBytes = if (partFile.exists()) partFile.length() else 0L
                val reqBuilder = Request.Builder()
                    .url(url)
                    .header("User-Agent", "ScribeLocal-Android/1.0.1")
                if (existingBytes > 0L) {
                    reqBuilder.header("Range", "bytes=$existingBytes-")
                }

                httpClient.newCall(reqBuilder.build()).execute().use { response ->
                    val isResume = response.code == 206
                    if (!response.isSuccessful && response.code != 416) {
                        throw IOException("HTTP ${response.code}: ${response.message}")
                    }
                    if (response.code == 416) {
                        partFile.delete()
                        throw IOException("Range mismatch, restarting file")
                    }

                    val body = response.body ?: throw IOException("Empty download body")
                    val appendMode = isResume && existingBytes > 0L
                    var downloadedThisFile = if (appendMode) existingBytes else 0L
                    val contentLen = body.contentLength()
                    val expectedFileBytes = if (contentLen > 0L) downloadedThisFile + contentLen else -1L

                    body.byteStream().use { input ->
                        FileOutputStream(partFile, appendMode).use { output ->
                            val buffer = ByteArray(64 * 1024)
                            var lastEmit = 0L
                            while (true) {
                                val read = input.read(buffer)
                                if (read == -1) break
                                output.write(buffer, 0, read)
                                downloadedThisFile += read

                                val now = System.currentTimeMillis()
                                if (now - lastEmit >= 150) {
                                    lastEmit = now
                                    val overall = completedBeforeBytes + downloadedThisFile
                                    val denom = maxOf(approxTotalBytes, overall + 1L)
                                    val frac = (overall.toFloat() / denom.toFloat()).coerceIn(0f, 0.99f)
                                    val dlMb = overall / (1024 * 1024)
                                    val totMb = maxOf(spec.approxSizeMb.toLong(), dlMb)
                                    val label = if (totalFiles > 1) {
                                        "Downloading $dlMb / $totMb MB (file $fileIndex/$totalFiles)"
                                    } else {
                                        "Downloading $dlMb / $totMb MB"
                                    }
                                    updateState(spec.id, ModelInstallState.Downloading(frac, label))
                                }
                            }
                        }
                    }

                    if (expectedFileBytes > 0L && partFile.length() < expectedFileBytes) {
                        throw IOException("Incomplete download (${partFile.length()} / $expectedFileBytes bytes)")
                    }
                }

                if (destFile.exists()) destFile.delete()
                if (!partFile.renameTo(destFile)) {
                    partFile.copyTo(destFile, overwrite = true)
                    partFile.delete()
                }
                return
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                lastError = e
                if (attempt < MAX_CHUNK_RETRIES) {
                    val waitSec = attempt * 2
                    updateState(
                        spec.id,
                        ModelInstallState.Downloading(
                            progress = (completedBeforeBytes.toFloat() / approxTotalBytes.toFloat()).coerceIn(0f, 0.95f),
                            statusText = "Network hiccup — retrying ($attempt/$MAX_CHUNK_RETRIES) in ${waitSec}s…"
                        )
                    )
                    delay(waitSec * 1000L)
                }
            }
        }
        throw lastError ?: IOException("Download failed after $MAX_CHUNK_RETRIES attempts")
    }

    private fun chunkLength(chunkIndex: Int, totalBytes: Long): Long {
        val start = chunkIndex * CHUNK_SIZE_BYTES
        return minOf(CHUNK_SIZE_BYTES, totalBytes - start)
    }

    private fun loadChunkBitmap(metaFile: File, numChunks: Int, expectedTotalBytes: Long): BooleanArray {
        val arr = BooleanArray(numChunks)
        if (!metaFile.exists()) return arr
        val lines = runCatching { metaFile.readLines() }.getOrDefault(emptyList())
        if (lines.size < 2) return arr
        if (lines[0].toLongOrNull() != expectedTotalBytes) return arr
        val bits = lines[1]
        for (i in 0 until minOf(numChunks, bits.length)) {
            arr[i] = bits[i] == '1'
        }
        return arr
    }

    private fun saveChunkBitmap(metaFile: File, totalBytes: Long, chunkDone: BooleanArray) {
        val sb = StringBuilder(chunkDone.size)
        for (done in chunkDone) sb.append(if (done) '1' else '0')
        metaFile.writeText("$totalBytes\n$sb")
    }

    private fun hasPartialProgress(spec: ModelSpec, tmp: File): Boolean {
        if (!tmp.exists()) return false
        return computeSavedBytes(spec, tmp) > 0L
    }

    private fun computeSavedBytes(spec: ModelSpec, tmp: File): Long {
        if (!tmp.exists()) return 0L
        var total = 0L
        for (f in spec.files) {
            val dest = File(tmp, f.fileName)
            if (dest.exists()) {
                total += dest.length()
                continue
            }
            val meta = File(tmp, "${f.fileName}.chunks")
            if (meta.exists()) {
                val lines = runCatching { meta.readLines() }.getOrDefault(emptyList())
                val fileBytes = lines.getOrNull(0)?.toLongOrNull() ?: 0L
                val bits = lines.getOrNull(1) ?: ""
                if (fileBytes > 0L) {
                    for (i in bits.indices) {
                        if (bits[i] == '1') total += chunkLength(i, fileBytes)
                    }
                }
            } else {
                val part = File(tmp, "${f.fileName}.part")
                if (part.exists()) total += part.length()
            }
        }
        return total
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
        val cached = findPreferredOnnx(dir, "cached_decode", excludeKeyword = "uncached") ?: return null
        val tokens = findFirstFile(dir) { it.name.endsWith("tokens.txt") } ?: return null
        return ResolvedMoonshineFiles(
            preprocessor = preprocessor.absolutePath,
            encoder = encoder.absolutePath,
            uncachedDecoder = uncached.absolutePath,
            cachedDecoder = cached.absolutePath,
            tokens = tokens.absolutePath
        )
    }

    private fun findPreferredOnnx(dir: File, keyword: String, excludeKeyword: String? = null): File? {
        val matches = dir.walkTopDown()
            .filter {
                it.isFile &&
                    it.name.endsWith(".onnx") &&
                    it.name.contains(keyword, ignoreCase = true) &&
                    (excludeKeyword == null || !it.name.contains(excludeKeyword, ignoreCase = true))
            }
            .toList()
        return matches.firstOrNull { it.name.contains("int8", ignoreCase = true) }
            ?: matches.firstOrNull()
    }

    private fun findFirstFile(dir: File, predicate: (File) -> Boolean): File? {
        return dir.walkTopDown().firstOrNull { it.isFile && predicate(it) }
    }

    private fun directorySize(dir: File): Long {
        if (!dir.exists()) return 0L
        return dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
    }

    private fun updateState(modelId: String, state: ModelInstallState) {
        _states.update { it + (modelId to state) }
    }
}
