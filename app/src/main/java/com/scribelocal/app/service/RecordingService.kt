package com.scribelocal.app.service

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.SileroVadModelConfig
import com.k2fsa.sherpa.onnx.SpeakerEmbeddingExtractor
import com.k2fsa.sherpa.onnx.SpeakerEmbeddingExtractorConfig
import com.k2fsa.sherpa.onnx.SpeakerEmbeddingManager
import com.k2fsa.sherpa.onnx.Vad
import com.k2fsa.sherpa.onnx.VadModelConfig
import com.scribelocal.app.MainActivity
import com.scribelocal.app.R
import com.scribelocal.app.ScribeLocalApp
import com.scribelocal.app.asr.LocalTranscriptionEngine
import com.scribelocal.app.audio.LiveTranscriptLine
import com.scribelocal.app.audio.RecordingPhase
import com.scribelocal.app.audio.RecordingStateHolder
import com.scribelocal.app.audio.RecordingUiState
import com.scribelocal.app.audio.WavFileHelper
import com.scribelocal.app.data.db.MeetingEntity
import com.scribelocal.app.data.db.MeetingStatus
import com.scribelocal.app.data.db.TranscriptSegmentEntity
import com.scribelocal.app.data.models.ModelCatalog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File
import java.io.RandomAccessFile
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.sqrt

class RecordingService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var recordingJob: Job? = null
    private var liveTranscriptionJob: Job? = null
    private var liveAudioChannel: Channel<FloatArray>? = null
    private var wakeLock: PowerManager.WakeLock? = null

    private val isPaused = AtomicBoolean(false)
    private val isStopping = AtomicBoolean(false)
    private val lineIdCounter = AtomicLong(1L)

    private var currentMeetingId: String? = null
    private var currentAudioPath: String? = null
    private var currentLiveModelId: String? = null
    private var currentLiveModelName: String? = null
    private var createdAtMs: Long = 0L
    private var recordedBytes: Long = 0L

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        ensureNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> startRecording()
            ACTION_PAUSE -> {
                isPaused.set(true)
                updateNotification("Recording paused")
                RecordingStateHolder.transform {
                    it.copy(phase = RecordingPhase.PAUSED, amplitude = 0f)
                }
            }
            ACTION_RESUME -> {
                isPaused.set(false)
                updateNotification("Recording meeting…")
                RecordingStateHolder.transform {
                    it.copy(phase = RecordingPhase.RECORDING)
                }
            }
            ACTION_STOP -> stopRecordingAndSave()
        }
        return START_NOT_STICKY
    }

    private fun startRecording() {
        if (recordingJob?.isActive == true) return
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO)
            != PackageManager.PERMISSION_GRANTED
        ) {
            stopSelf()
            return
        }

        val notification = buildNotification("Recording meeting • 00:00", paused = false)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }

        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "ScribeLocal::RecordingWakeLock")
            .apply { acquire(6 * 60 * 60 * 1000L) }

        val meetingId = UUID.randomUUID().toString()
        val now = System.currentTimeMillis()
        val fileName = com.scribelocal.app.audio.AudioStorageHelper.buildRecordingFileName("Meeting", now)
        val audioPath = com.scribelocal.app.audio.AudioStorageHelper.createRecordingTarget(applicationContext, fileName)

        currentMeetingId = meetingId
        currentAudioPath = audioPath
        currentLiveModelId = null
        currentLiveModelName = null
        createdAtMs = now
        recordedBytes = 0L
        isPaused.set(false)
        isStopping.set(false)
        lineIdCounter.set(1L)

        val defaultTitle = "Meeting " + SimpleDateFormat("MMM d, h:mm a", Locale.getDefault()).format(Date(now))
        val app = application as ScribeLocalApp

        serviceScope.launch {
            app.database.meetingDao().upsertMeeting(
                MeetingEntity(
                    id = meetingId,
                    title = defaultTitle,
                    createdAtMs = now,
                    durationMs = 0L,
                    audioPath = audioPath,
                    status = MeetingStatus.RECORDING
                )
            )
        }

        RecordingStateHolder.update(
            RecordingUiState(
                phase = RecordingPhase.RECORDING,
                meetingId = meetingId,
                elapsedMs = 0L,
                amplitude = 0f,
                liveStatus = "Initializing live transcript…",
                liveLines = emptyList()
            )
        )

        val channel = Channel<FloatArray>(capacity = 256, onBufferOverflow = BufferOverflow.DROP_OLDEST)
        liveAudioChannel = channel
        liveTranscriptionJob = startLiveTranscriptionLoop(app, channel)

        recordingJob = serviceScope.launch {
            val minBuf = AudioRecord.getMinBufferSize(
                WavFileHelper.SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT
            ).coerceAtLeast(4096)

            val audioRecord = AudioRecord(
                MediaRecorder.AudioSource.VOICE_RECOGNITION,
                WavFileHelper.SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                minBuf * 2
            )

            val writeChunk: (ByteArray, Int) -> Unit
            val syncHeader: (Long) -> Unit
            val closeOutput: () -> Unit

            if (com.scribelocal.app.audio.AudioStorageHelper.isContentUri(audioPath)) {
                val pfd = contentResolver.openFileDescriptor(android.net.Uri.parse(audioPath), "rw")
                    ?: throw IllegalStateException("Cannot open public recording file")
                val fos = java.io.FileOutputStream(pfd.fileDescriptor)
                val ch = fos.channel
                WavFileHelper.writeHeader(ch, 0L)
                ch.position(WavFileHelper.HEADER_SIZE.toLong())
                writeChunk = { bytes, len ->
                    val bb = java.nio.ByteBuffer.wrap(bytes, 0, len)
                    while (bb.hasRemaining()) ch.write(bb)
                }
                syncHeader = { total -> WavFileHelper.writeHeader(ch, total) }
                closeOutput = {
                    runCatching { fos.close() }
                    runCatching { pfd.close() }
                }
            } else {
                val raf = RandomAccessFile(File(audioPath), "rw")
                WavFileHelper.writeHeader(raf, 0L)
                raf.seek(WavFileHelper.HEADER_SIZE.toLong())
                writeChunk = { bytes, len -> raf.write(bytes, 0, len) }
                syncHeader = { total ->
                    val pos = raf.filePointer
                    WavFileHelper.writeHeader(raf, total)
                    raf.seek(pos)
                }
                closeOutput = { runCatching { raf.close() } }
            }

            try {
                val buffer = ByteArray(minBuf)
                audioRecord.startRecording()

                var lastUiUpdate = 0L
                var lastHeaderSync = 0L
                var lastNotifUpdate = 0L

                while (isActive && !isStopping.get()) {
                    if (isPaused.get()) {
                        delay(100)
                        continue
                    }
                    val read = audioRecord.read(buffer, 0, buffer.size)
                    if (read > 0) {
                        writeChunk(buffer, read)
                        recordedBytes += read

                        val floatChunk = pcm16ToFloats(buffer, read)
                        channel.trySend(floatChunk)

                        val elapsedMs = (recordedBytes * 1000L) / (WavFileHelper.SAMPLE_RATE * 2L)
                        val nowMs = System.currentTimeMillis()

                        if (nowMs - lastUiUpdate >= 80) {
                            lastUiUpdate = nowMs
                            val amp = computeRmsAmplitude(floatChunk)
                            RecordingStateHolder.transform {
                                it.copy(
                                    phase = RecordingPhase.RECORDING,
                                    meetingId = meetingId,
                                    elapsedMs = elapsedMs,
                                    amplitude = amp
                                )
                            }
                        }

                        if (nowMs - lastNotifUpdate >= 1000) {
                            lastNotifUpdate = nowMs
                            updateNotification("Recording meeting • ${formatDuration(elapsedMs)}")
                        }

                        if (nowMs - lastHeaderSync >= 10_000) {
                            lastHeaderSync = nowMs
                            syncHeader(recordedBytes)
                        }
                    }
                }
            } finally {
                runCatching { audioRecord.stop() }
                runCatching { audioRecord.release() }
                runCatching { syncHeader(recordedBytes) }
                closeOutput()
                channel.close()
            }
        }
    }

    private fun startLiveTranscriptionLoop(
        app: ScribeLocalApp,
        channel: Channel<FloatArray>
    ): Job = serviceScope.launch(Dispatchers.Default) {
        val settings = app.settingsRepository.getSettings()
        if (!settings.enableLiveTranscript) {
            RecordingStateHolder.transform { it.copy(liveStatus = "Live transcript off (Settings)") }
            for (ignored in channel) { /* drain */ }
            return@launch
        }

        val spec = selectLiveAsrModel(
            activeModelId = settings.activeAsrModelId,
            language = settings.transcriptionLanguage,
            isInstalled = { app.modelManager.isInstalled(it) }
        )
        if (spec == null) {
            RecordingStateHolder.transform {
                it.copy(liveStatus = "Download a model in Models tab for live transcript")
            }
            for (ignored in channel) { /* drain */ }
            return@launch
        }

        currentLiveModelId = spec.id
        currentLiveModelName = spec.name
        val selectedLangs = settings.selectedLanguages
        val effectiveLang = when {
            !spec.supportsLanguageSelection -> "en"
            selectedLangs.size == 1 -> selectedLangs.first()
            else -> "auto"
        }
        val isFastPreview = spec.id != settings.activeAsrModelId
        RecordingStateHolder.transform {
            it.copy(liveStatus = "Loading ${spec.name}${if (isFastPreview) " (fast live)" else ""}…")
        }

        var recognizer: OfflineRecognizer? = null
        var vad: Vad? = null
        var spkExtractor: SpeakerEmbeddingExtractor? = null
        var spkManager: SpeakerEmbeddingManager? = null

        try {
            val engine = LocalTranscriptionEngine(applicationContext, app.modelManager)
            // Cap live-pass threads to 2 for lower battery & thermal impact during 1-2h meetings
            recognizer = engine.buildOfflineRecognizer(
                spec = spec,
                languageCode = effectiveLang,
                numThreads = settings.numThreads.coerceIn(1, 2)
            )

            val vadPath = app.modelManager.resolveVadModelPath()
            if (vadPath != null) {
                val silero = SileroVadModelConfig(
                    model = vadPath,
                    threshold = 0.25f,
                    minSilenceDuration = 0.35f,
                    minSpeechDuration = 0.20f,
                    windowSize = 512,
                    maxSpeechDuration = 6.0f
                )
                val vadCfg = VadModelConfig(
                    sileroVadModelConfig = silero,
                    sampleRate = WavFileHelper.SAMPLE_RATE,
                    numThreads = 1,
                    provider = "cpu",
                    debug = false
                )
                vad = Vad(null, vadCfg)
            }

            if (settings.enableDiarization) {
                val embPath = app.modelManager.resolveDiarizationEmbeddingPath()
                if (embPath != null) {
                    runCatching {
                        val ext = SpeakerEmbeddingExtractor(
                            null,
                            SpeakerEmbeddingExtractorConfig(
                                model = embPath,
                                numThreads = 2,
                                debug = false,
                                provider = "cpu"
                            )
                        )
                        spkExtractor = ext
                        spkManager = SpeakerEmbeddingManager(ext.dim())
                    }
                }
            }

            val spkTag = if (spkExtractor != null) " + Live Speakers" else ""
            RecordingStateHolder.transform { it.copy(liveStatus = "Live • ${spec.name}$spkTag") }

            var lastSpeakerIdx = -1
            val identifySpeaker: (FloatArray) -> Int = { samples ->
                val ext = spkExtractor
                val mgr = spkManager
                if (ext == null || mgr == null) {
                    -1
                } else {
                    val assigned = identifyLiveSpeaker(
                        extractor = ext,
                        manager = mgr,
                        samples = samples,
                        expectedSpeakers = settings.expectedSpeakers,
                        fallbackSpeaker = lastSpeakerIdx
                    )
                    if (assigned >= 0) lastSpeakerIdx = assigned
                    assigned
                }
            }

            if (vad != null) {
                runVadLiveLoop(channel, vad, recognizer, identifySpeaker)
            } else {
                runFixedWindowLiveLoop(channel, recognizer, identifySpeaker)
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Throwable) {
            RecordingStateHolder.transform {
                it.copy(liveStatus = "Live transcript paused: ${e.message ?: e::class.simpleName}")
            }
        } finally {
            runCatching { spkManager?.release() }
            runCatching { spkExtractor?.release() }
            runCatching { vad?.release() }
            runCatching { recognizer?.release() }
        }
    }

    private fun identifyLiveSpeaker(
        extractor: SpeakerEmbeddingExtractor,
        manager: SpeakerEmbeddingManager,
        samples: FloatArray,
        expectedSpeakers: Int,
        fallbackSpeaker: Int
    ): Int {
        val stream = extractor.createStream()
        return try {
            stream.acceptWaveform(samples, WavFileHelper.SAMPLE_RATE)
            stream.inputFinished()
            if (!extractor.isReady(stream)) return fallbackSpeaker
            val emb = extractor.compute(stream)
            if (emb.isEmpty()) return fallbackSpeaker

            val matched = manager.search(emb, 0.50f)
            if (matched.isNotEmpty()) {
                matched.toIntOrNull() ?: fallbackSpeaker
            } else if (samples.size >= WavFileHelper.SAMPLE_RATE) {
                // Only enroll a new speaker from >= 1.0s of speech so short interjections don't create phantom speakers
                val nextIdx = manager.numSpeakers()
                if (expectedSpeakers <= 0 || nextIdx < expectedSpeakers) {
                    manager.add(nextIdx.toString(), emb)
                    nextIdx
                } else {
                    manager.search(emb, 0.0f).toIntOrNull() ?: 0
                }
            } else if (fallbackSpeaker >= 0) {
                fallbackSpeaker
            } else {
                manager.add("0", emb)
                0
            }
        } catch (_: Exception) {
            fallbackSpeaker
        } finally {
            stream.release()
        }
    }

    private suspend fun runVadLiveLoop(
        channel: Channel<FloatArray>,
        vad: Vad,
        recognizer: OfflineRecognizer,
        identifySpeaker: (FloatArray) -> Int
    ) {
        val windowSize = 512
        val residual = FloatArray(windowSize)
        var residualLen = 0

        // Rolling partial buffer: emits in-progress captions every ~2.5s of continuous speech
        val partialIntervalSamples = (2.5f * WavFileHelper.SAMPLE_RATE).toInt()
        val maxPartialSamples = 8 * WavFileHelper.SAMPLE_RATE
        val partialBuf = FloatArray(maxPartialSamples)
        var partialLen = 0
        var samplesSinceLastPartial = 0

        for (chunk in channel) {
            var offset = 0
            while (offset < chunk.size) {
                val toCopy = minOf(windowSize - residualLen, chunk.size - offset)
                System.arraycopy(chunk, offset, residual, residualLen, toCopy)
                residualLen += toCopy
                offset += toCopy

                if (residualLen == windowSize) {
                    vad.acceptWaveform(residual)
                    residualLen = 0

                    val committed = drainVadSegments(vad, recognizer, identifySpeaker)
                    if (committed > 0) {
                        partialLen = 0
                        samplesSinceLastPartial = 0
                    } else if (vad.isSpeechDetected()) {
                        if (partialLen + windowSize <= maxPartialSamples) {
                            System.arraycopy(residual, 0, partialBuf, partialLen, windowSize)
                            partialLen += windowSize
                        } else {
                            val shift = windowSize
                            System.arraycopy(partialBuf, shift, partialBuf, 0, maxPartialSamples - shift)
                            System.arraycopy(residual, 0, partialBuf, maxPartialSamples - shift, shift)
                            partialLen = maxPartialSamples
                        }
                        samplesSinceLastPartial += windowSize
                        if (samplesSinceLastPartial >= partialIntervalSamples && partialLen >= WavFileHelper.SAMPLE_RATE) {
                            samplesSinceLastPartial = 0
                            decodePartialPreview(recognizer, partialBuf.copyOf(partialLen))
                        }
                    } else if (partialLen > 0) {
                        partialLen = 0
                        samplesSinceLastPartial = 0
                        RecordingStateHolder.transform {
                            if (it.livePartialText.isNotEmpty()) it.copy(livePartialText = "") else it
                        }
                    }
                }
            }
        }

        if (residualLen > 0) {
            vad.acceptWaveform(residual.copyOf(residualLen))
        }
        vad.flush()
        drainVadSegments(vad, recognizer, identifySpeaker)
        RecordingStateHolder.transform {
            if (it.livePartialText.isNotEmpty()) it.copy(livePartialText = "") else it
        }
    }

    private fun decodePartialPreview(recognizer: OfflineRecognizer, samples: FloatArray) {
        val stream = recognizer.createStream()
        try {
            stream.acceptWaveform(samples, WavFileHelper.SAMPLE_RATE)
            recognizer.decode(stream)
            val text = recognizer.getResult(stream).text.trim()
            if (text.isNotEmpty()) {
                RecordingStateHolder.transform { it.copy(livePartialText = text) }
            }
        } finally {
            stream.release()
        }
    }

    private fun drainVadSegments(
        vad: Vad,
        recognizer: OfflineRecognizer,
        identifySpeaker: (FloatArray) -> Int
    ): Int {
        var count = 0
        while (!vad.empty()) {
            val seg = vad.front()
            vad.pop()
            val startMs = (seg.start * 1000L) / WavFileHelper.SAMPLE_RATE
            val endMs = ((seg.start + seg.samples.size) * 1000L) / WavFileHelper.SAMPLE_RATE
            decodeAndPublish(recognizer, seg.samples, startMs, endMs, identifySpeaker)
            count++
        }
        return count
    }

    private suspend fun runFixedWindowLiveLoop(
        channel: Channel<FloatArray>,
        recognizer: OfflineRecognizer,
        identifySpeaker: (FloatArray) -> Int
    ) {
        // Fallback when Silero VAD isn't downloaded yet: 5-second windows
        val targetSamples = 5 * WavFileHelper.SAMPLE_RATE
        val acc = FloatArray(targetSamples)
        var accLen = 0
        var totalSamplesSeen = 0L

        for (chunk in channel) {
            var offset = 0
            while (offset < chunk.size) {
                val toCopy = minOf(targetSamples - accLen, chunk.size - offset)
                System.arraycopy(chunk, offset, acc, accLen, toCopy)
                accLen += toCopy
                offset += toCopy

                if (accLen == targetSamples) {
                    val startMs = (totalSamplesSeen * 1000L) / WavFileHelper.SAMPLE_RATE
                    val endMs = ((totalSamplesSeen + accLen) * 1000L) / WavFileHelper.SAMPLE_RATE
                    totalSamplesSeen += accLen
                    if (computeRmsAmplitude(acc) > 0.008f) {
                        decodeAndPublish(recognizer, acc.copyOf(), startMs, endMs, identifySpeaker)
                    }
                    accLen = 0
                }
            }
        }

        if (accLen > WavFileHelper.SAMPLE_RATE / 2) {
            val tail = acc.copyOf(accLen)
            val startMs = (totalSamplesSeen * 1000L) / WavFileHelper.SAMPLE_RATE
            val endMs = ((totalSamplesSeen + accLen) * 1000L) / WavFileHelper.SAMPLE_RATE
            if (computeRmsAmplitude(tail) > 0.008f) {
                decodeAndPublish(recognizer, tail, startMs, endMs, identifySpeaker)
            }
        }
    }

    private fun decodeAndPublish(
        recognizer: OfflineRecognizer,
        samples: FloatArray,
        startMs: Long,
        endMs: Long,
        identifySpeaker: (FloatArray) -> Int
    ) {
        val stream = recognizer.createStream()
        try {
            stream.acceptWaveform(samples, WavFileHelper.SAMPLE_RATE)
            recognizer.decode(stream)
            val text = recognizer.getResult(stream).text.trim()
            if (text.isNotEmpty()) {
                val speakerIdx = identifySpeaker(samples)
                val line = LiveTranscriptLine(
                    id = lineIdCounter.getAndIncrement(),
                    startMs = startMs,
                    endMs = endMs,
                    text = text,
                    speakerIndex = speakerIdx
                )
                RecordingStateHolder.transform { state ->
                    state.copy(liveLines = state.liveLines + line, livePartialText = "")
                }
            }
        } finally {
            stream.release()
        }
    }

    private fun stopRecordingAndSave() {
        if (isStopping.getAndSet(true)) return
        val meetingId = currentMeetingId
        val app = application as ScribeLocalApp

        serviceScope.launch {
            recordingJob?.join()
            // Wait for live recognizer to flush final phrase and release native memory cleanly
            liveTranscriptionJob?.join()

            val durationMs = (recordedBytes * 1000L) / (WavFileHelper.SAMPLE_RATE * 2L)
            currentAudioPath?.let { path ->
                com.scribelocal.app.audio.AudioStorageHelper.finalizePendingRecording(applicationContext, path, durationMs)
            }
            val capturedLines = RecordingStateHolder.state.value.liveLines

            if (meetingId != null) {
                val existing = app.database.meetingDao().getMeeting(meetingId)
                val settings = app.settingsRepository.getSettings()
                val activeSpec = ModelCatalog.findById(settings.activeAsrModelId)
                val activeModelReady = app.modelManager.isInstalled(settings.activeAsrModelId)

                if (existing != null) {
                    app.database.meetingDao().updateMeeting(
                        existing.copy(
                            durationMs = durationMs,
                            status = MeetingStatus.RECORDED
                        )
                    )
                }

                // Persist live transcript immediately as its own run so the user sees it right away
                if (capturedLines.isNotEmpty()) {
                    val liveRunId = UUID.randomUUID().toString()
                    val liveEntities = capturedLines.map { line ->
                        TranscriptSegmentEntity(
                            meetingId = meetingId,
                            runId = liveRunId,
                            speakerIndex = line.speakerIndex,
                            startMs = line.startMs,
                            endMs = line.endMs,
                            text = line.text
                        )
                    }
                    val stats = com.scribelocal.app.asr.TranscriptStatsAnalyzer.analyze(
                        segments = liveEntities,
                        audioDurationMs = durationMs,
                        fallbackLanguage = settings.transcriptionLanguage
                    )
                    val liveRun = com.scribelocal.app.data.db.TranscriptRunEntity(
                        runId = liveRunId,
                        meetingId = meetingId,
                        createdAtMs = System.currentTimeMillis(),
                        modelId = currentLiveModelId ?: activeSpec?.id ?: settings.activeAsrModelId,
                        modelName = "${currentLiveModelName ?: activeSpec?.name ?: settings.activeAsrModelId} (Live)",
                        languageRequested = com.scribelocal.app.data.settings.AppSettings.formatLanguageSummary(settings.transcriptionLanguage),
                        isLivePass = true,
                        audioDurationMs = durationMs,
                        speechDurationMs = stats.speechDurationMs,
                        silencePercent = stats.silencePercent,
                        speakerCount = stats.speakerCount,
                        wordCount = stats.wordCount,
                        charCount = stats.charCount,
                        segmentCount = stats.segmentCount,
                        languagesBreakdown = stats.languagesBreakdown,
                        estimatedConfidencePercent = stats.estimatedConfidencePercent,
                        speakerTalkTimeSummary = stats.speakerTalkTimeSummary,
                        expectedSpeakersRequested = settings.expectedSpeakers
                    )
                    val snippet = liveEntities.take(2).joinToString(" ") { it.text }.take(180)
                    app.database.meetingDao().saveNewTranscriptRun(
                        meetingId = meetingId,
                        run = liveRun,
                        segments = liveEntities,
                        snippet = snippet
                    )
                }

                // Run full post-meeting polish pass (diarization + higher-accuracy model) in background
                val usedFastLivePreview = currentLiveModelId != null && currentLiveModelId != settings.activeAsrModelId
                val shouldRunPostPass = settings.autoTranscribeAfterRecording &&
                    activeModelReady &&
                    durationMs >= 1000L &&
                    ((settings.enableDiarization && app.modelManager.isDiarizationReady()) ||
                        usedFastLivePreview ||
                        capturedLines.isEmpty())

                if (shouldRunPostPass) {
                    TranscriptionService.start(applicationContext, meetingId)
                }
            }

            RecordingStateHolder.reset()
            releaseWakeLock()
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
    }

    override fun onDestroy() {
        liveAudioChannel?.close()
        releaseWakeLock()
        serviceScope.cancel()
        super.onDestroy()
    }

    private fun releaseWakeLock() {
        wakeLock?.let {
            if (it.isHeld) runCatching { it.release() }
        }
        wakeLock = null
    }

    private fun pcm16ToFloats(pcmBytes: ByteArray, length: Int): FloatArray {
        val samples = length / 2
        val out = FloatArray(samples)
        for (i in 0 until samples) {
            val lo = pcmBytes[i * 2].toInt() and 0xFF
            val hi = pcmBytes[i * 2 + 1].toInt()
            val sample = ((hi shl 8) or lo).toShort()
            out[i] = sample / 32768.0f
        }
        return out
    }

    private fun computeRmsAmplitude(samples: FloatArray): Float {
        if (samples.isEmpty()) return 0f
        var sumSq = 0.0
        for (s in samples) sumSq += s * s
        val rms = sqrt(sumSq / samples.size)
        return (rms * 4.0).toFloat().coerceIn(0f, 1f)
    }

    private fun ensureNotificationChannel() {
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val channel = NotificationChannel(
            CHANNEL_ID,
            "Meeting Recording",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "Shows an ongoing banner while ScribeLocal is recording a meeting."
            setShowBadge(false)
        }
        manager.createNotificationChannel(channel)
    }

    private fun updateNotification(contentText: String) {
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        manager.notify(NOTIFICATION_ID, buildNotification(contentText, isPaused.get()))
    }

    private fun buildNotification(contentText: String, paused: Boolean): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val toggleAction = if (paused) {
            val resumePi = PendingIntent.getService(
                this,
                1,
                Intent(this, RecordingService::class.java).apply { action = ACTION_RESUME },
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            NotificationCompat.Action(0, "Resume", resumePi)
        } else {
            val pausePi = PendingIntent.getService(
                this,
                1,
                Intent(this, RecordingService::class.java).apply { action = ACTION_PAUSE },
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            NotificationCompat.Action(0, "Pause", pausePi)
        }

        val stopPi = PendingIntent.getService(
            this,
            2,
            Intent(this, RecordingService::class.java).apply { action = ACTION_STOP },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("ScribeLocal • In-Person Meeting")
            .setContentText(contentText)
            .setSmallIcon(R.drawable.ic_mic_notification)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setContentIntent(openIntent)
            .addAction(toggleAction)
            .addAction(0, "Stop", stopPi)
            .build()
    }

    companion object {
        private const val CHANNEL_ID = "scribelocal_recording_channel"
        private const val NOTIFICATION_ID = 1001

        const val ACTION_START = "com.scribelocal.app.action.START_RECORDING"
        const val ACTION_PAUSE = "com.scribelocal.app.action.PAUSE_RECORDING"
        const val ACTION_RESUME = "com.scribelocal.app.action.RESUME_RECORDING"
        const val ACTION_STOP = "com.scribelocal.app.action.STOP_RECORDING"

        fun start(context: Context) {
            val intent = Intent(context, RecordingService::class.java).apply { action = ACTION_START }
            ContextCompat.startForegroundService(context, intent)
        }

        fun pause(context: Context) {
            context.startService(Intent(context, RecordingService::class.java).apply { action = ACTION_PAUSE })
        }

        fun resume(context: Context) {
            context.startService(Intent(context, RecordingService::class.java).apply { action = ACTION_RESUME })
        }

        fun stop(context: Context) {
            context.startService(Intent(context, RecordingService::class.java).apply { action = ACTION_STOP })
        }

        /**
         * Selects the fastest installed model suitable for low-latency, battery-friendly live captions
         * while recording. When a lightweight preview model (Moonshine Base EN or Whisper Base) is
         * installed alongside a heavier active model (Parakeet 0.6B or Whisper Large-v3 Turbo),
         * live captions use the fast model and the heavier model runs as a background polish pass.
         */
        internal fun selectLiveAsrModel(
            activeModelId: String,
            language: String,
            isInstalled: (String) -> Boolean
        ): com.scribelocal.app.data.models.ModelSpec? {
            val activeSpec = ModelCatalog.findById(activeModelId)
            val isEnglish = language == "en" || (activeSpec != null && !activeSpec.supportsLanguageSelection)
            val isHeavyActive = activeModelId in setOf(
                "parakeet-tdt-0.6b-v2-int8",
                "parakeet-tdt-0.6b-v3-int8",
                "whisper-large-v3-turbo",
                "whisper-small"
            )

            if (isHeavyActive) {
                if (isEnglish && isInstalled("moonshine-base-en-int8")) {
                    return ModelCatalog.findById("moonshine-base-en-int8")
                }
                if (isInstalled("whisper-base")) {
                    return ModelCatalog.findById("whisper-base")
                }
            }

            return if (activeSpec != null && isInstalled(activeSpec.id)) activeSpec else null
        }

        fun formatDuration(ms: Long): String {
            val totalSeconds = (ms / 1000L).coerceAtLeast(0L)
            val hours = totalSeconds / 3600
            val minutes = (totalSeconds % 3600) / 60
            val seconds = totalSeconds % 60
            return if (hours > 0) {
                String.format(Locale.US, "%d:%02d:%02d", hours, minutes, seconds)
            } else {
                String.format(Locale.US, "%02d:%02d", minutes, seconds)
            }
        }
    }
}
