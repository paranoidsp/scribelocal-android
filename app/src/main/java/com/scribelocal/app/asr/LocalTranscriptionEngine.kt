package com.scribelocal.app.asr

import com.k2fsa.sherpa.onnx.FastClusteringConfig
import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.OfflineModelConfig
import com.k2fsa.sherpa.onnx.OfflineMoonshineModelConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
import com.k2fsa.sherpa.onnx.OfflineSpeakerDiarization
import com.k2fsa.sherpa.onnx.OfflineSpeakerDiarizationConfig
import com.k2fsa.sherpa.onnx.OfflineSpeakerSegmentationModelConfig
import com.k2fsa.sherpa.onnx.OfflineSpeakerSegmentationPyannoteModelConfig
import com.k2fsa.sherpa.onnx.OfflineTransducerModelConfig
import com.k2fsa.sherpa.onnx.OfflineWhisperModelConfig
import com.k2fsa.sherpa.onnx.SileroVadModelConfig
import com.k2fsa.sherpa.onnx.SpeakerEmbeddingExtractorConfig
import com.k2fsa.sherpa.onnx.Vad
import com.k2fsa.sherpa.onnx.VadModelConfig
import com.scribelocal.app.audio.WavFileHelper
import com.scribelocal.app.data.db.TranscriptRunEntity
import com.scribelocal.app.data.db.TranscriptSegmentEntity
import com.scribelocal.app.data.models.AsrArchitecture
import com.scribelocal.app.data.models.ModelCatalog
import com.scribelocal.app.data.models.ModelManager
import com.scribelocal.app.data.models.ModelSpec
import com.scribelocal.app.data.settings.AppSettings
import java.io.File
import java.util.UUID
import kotlin.math.max
import kotlin.math.min

data class TranscriptionOutput(
    val run: TranscriptRunEntity,
    val segments: List<TranscriptSegmentEntity>
)

internal data class RawSpeechChunk(
    val startMs: Long,
    val endMs: Long,
    val samples: FloatArray,
    val speakerHint: Int = -1
)

internal data class DiarizationTurn(
    val startMs: Long,
    val endMs: Long,
    val speaker: Int,
    val confidence: Float = 0f
)

internal data class SpeechWindow(
    val startMs: Long,
    val endMs: Long,
    val speakerHint: Int = -1
)

internal data class RawTranscriptPiece(
    val startMs: Long,
    val endMs: Long,
    val text: String,
    val speakerHint: Int = -1
)

class TranscriptionYieldedException : Exception("Paused for active live recording")

class LocalTranscriptionEngine(
    private val context: android.content.Context,
    private val modelManager: ModelManager
) {

    suspend fun transcribeAndDiarize(
        meetingId: String,
        audioPath: String,
        settings: AppSettings,
        overrideModelId: String? = null,
        overrideLanguage: String? = null,
        overrideExpectedSpeakers: Int? = null,
        shouldYield: () -> Boolean = { false },
        onProgress: suspend (percent: Int, stage: String) -> Unit
    ): TranscriptionOutput {
        if (!WavFileHelper.existsAndNonEmpty(context, audioPath)) {
            throw IllegalStateException("Audio file is missing or empty.")
        }

        val totalStartMs = System.currentTimeMillis()
        val runId = UUID.randomUUID().toString()
        val audioDurationMs = (WavFileHelper.getTotalSamples(context, audioPath) * 1000L) / WavFileHelper.SAMPLE_RATE

        val modelId = overrideModelId ?: settings.activeAsrModelId
        val modelSpec = ModelCatalog.findById(modelId)
            ?: throw IllegalStateException("Unknown ASR model: $modelId")
        if (!modelManager.isInstalled(modelId)) {
            throw IllegalStateException("Model '${modelSpec.name}' is not downloaded. Download it in the Models tab first.")
        }

        val rawLangSpec = if (modelSpec.supportsLanguageSelection) {
            overrideLanguage ?: settings.transcriptionLanguage
        } else {
            modelSpec.languages.firstOrNull() ?: "English"
        }
        val allowedLangs = if (modelSpec.supportsLanguageSelection) {
            AppSettings.parseLanguageList(rawLangSpec)
        } else {
            emptyList()
        }
        // Single selected language -> lock Whisper directly; 2+ selected -> auto-detect constrained to allowedLangs
        val primaryRecognizerLang = when {
            !modelSpec.supportsLanguageSelection -> "en"
            allowedLangs.size == 1 -> allowedLangs.first()
            else -> "auto"
        }

        if (shouldYield()) throw TranscriptionYieldedException()

        val effectiveSettings = if (overrideExpectedSpeakers != null) {
            settings.copy(
                enableDiarization = true,
                expectedSpeakers = overrideExpectedSpeakers.coerceIn(0, 10)
            )
        } else {
            settings
        }

        var diarizationMs = 0L
        val diarizationTurns = if (effectiveSettings.enableDiarization && modelManager.isDiarizationReady()) {
            onProgress(5, "Separating speakers (diarization)…")
            val diarStart = System.currentTimeMillis()
            val turns = runSpeakerDiarization(audioPath, effectiveSettings, shouldYield) { pct, stage ->
                kotlinx.coroutines.runBlocking { onProgress(pct, stage) }
            }
            diarizationMs = System.currentTimeMillis() - diarStart
            turns
        } else {
            emptyList()
        }

        if (shouldYield()) throw TranscriptionYieldedException()

        val vadStart = System.currentTimeMillis()
        val speechWindows: List<SpeechWindow> = if (diarizationTurns.isNotEmpty()) {
            onProgress(35, "Preparing speaker turns…")
            buildTurnWindows(diarizationTurns, audioDurationMs)
        } else {
            onProgress(10, "Detecting speech segments…")
            extractSpeechWindows(audioPath, effectiveSettings.numThreads, audioDurationMs)
        }
        val vadMs = System.currentTimeMillis() - vadStart

        if (speechWindows.isEmpty()) {
            val totalMs = System.currentTimeMillis() - totalStartMs
            val emptyRun = TranscriptRunEntity(
                runId = runId,
                meetingId = meetingId,
                createdAtMs = System.currentTimeMillis(),
                modelId = modelSpec.id,
                modelName = modelSpec.name,
                languageRequested = AppSettings.formatLanguageSummary(rawLangSpec),
                isLivePass = false,
                vadMs = vadMs,
                diarizationMs = diarizationMs,
                totalProcessingMs = totalMs,
                audioDurationMs = audioDurationMs,
                silencePercent = 100f,
                expectedSpeakersRequested = effectiveSettings.expectedSpeakers
            )
            return TranscriptionOutput(run = emptyRun, segments = emptyList())
        }

        if (shouldYield()) throw TranscriptionYieldedException()

        onProgress(38, "Loading ${modelSpec.name}…")
        val loadStart = System.currentTimeMillis()
        val recognizer = buildOfflineRecognizer(modelSpec, primaryRecognizerLang, effectiveSettings.numThreads)
        val modelLoadMs = System.currentTimeMillis() - loadStart

        val rawPieces = mutableListOf<RawTranscriptPiece>()
        val detectedLangs = mutableListOf<String>()
        val fallbackRecognizers = mutableMapOf<String, OfflineRecognizer>()
        val decodeStart = System.currentTimeMillis()

        try {
            val total = speechWindows.size
            for ((index, win) in speechWindows.withIndex()) {
                if (shouldYield()) throw TranscriptionYieldedException()

                val pct = 40 + ((index.toFloat() / total) * 52f).toInt()
                onProgress(pct, "Transcribing speech (${index + 1}/$total)…")

                // Stream-read each window on demand to keep peak audio RAM < 2 MB even on 2-3h meetings
                val startSample = (win.startMs * WavFileHelper.SAMPLE_RATE) / 1000L
                val endSample = (win.endMs * WavFileHelper.SAMPLE_RATE) / 1000L
                val numSamples = (endSample - startSample).toInt()
                if (numSamples <= 0) continue
                val samples = WavFileHelper.readFloatWindow(context, audioPath, startSample, numSamples)
                if (samples.isEmpty()) continue

                var text: String
                var detectedLang: String
                val stream = recognizer.createStream()
                try {
                    stream.acceptWaveform(samples, WavFileHelper.SAMPLE_RATE)
                    recognizer.decode(stream)
                    val result = recognizer.getResult(stream)
                    text = result.text.trim()
                    detectedLang = result.lang.trim().lowercase()
                } finally {
                    stream.release()
                }

                // If user constrained Whisper to specific languages (e.g. English + Telugu) and auto-detect
                // drifted into an unselected language (e.g. Urdu, Tamil, Welsh), re-decode with the closest allowed language.
                if (modelSpec.architecture == AsrArchitecture.WHISPER && allowedLangs.size >= 2) {
                    val constrainedLang = resolveConstrainedLanguage(detectedLang, allowedLangs)
                    if (constrainedLang != null && constrainedLang != detectedLang) {
                        val lockedRec = fallbackRecognizers.getOrPut(constrainedLang) {
                            buildOfflineRecognizer(modelSpec, constrainedLang, effectiveSettings.numThreads)
                        }
                        val retryStream = lockedRec.createStream()
                        try {
                            retryStream.acceptWaveform(samples, WavFileHelper.SAMPLE_RATE)
                            lockedRec.decode(retryStream)
                            val retryText = lockedRec.getResult(retryStream).text.trim()
                            if (retryText.isNotEmpty()) {
                                text = retryText
                                detectedLang = constrainedLang
                            }
                        } finally {
                            retryStream.release()
                        }
                    }
                }

                if (detectedLang.isNotBlank()) {
                    detectedLangs.add(detectedLang)
                }
                if (text.isNotEmpty()) {
                    rawPieces.add(RawTranscriptPiece(win.startMs, win.endMs, text, win.speakerHint))
                }
            }
        } finally {
            fallbackRecognizers.values.forEach { runCatching { it.release() } }
            recognizer.release()
        }
        val asrDecodeMs = System.currentTimeMillis() - decodeStart
        onProgress(95, "Aligning speakers & computing stats…")
        val aligned = alignAndMerge(meetingId, runId, rawPieces, diarizationTurns)
        val totalProcessingMs = System.currentTimeMillis() - totalStartMs

        val langDisplay = if (modelSpec.supportsLanguageSelection) {
            AppSettings.formatLanguageSummary(rawLangSpec)
        } else {
            rawLangSpec
        }

        val stats = TranscriptStatsAnalyzer.analyze(
            segments = aligned,
            audioDurationMs = audioDurationMs,
            detectedLangTags = detectedLangs,
            diarizationConfidences = diarizationTurns.map { it.confidence },
            fallbackLanguage = langDisplay
        )

        val runEntity = TranscriptRunEntity(
            runId = runId,
            meetingId = meetingId,
            createdAtMs = System.currentTimeMillis(),
            modelId = modelSpec.id,
            modelName = modelSpec.name,
            languageRequested = langDisplay,
            isLivePass = false,
            vadMs = vadMs,
            modelLoadMs = modelLoadMs,
            asrDecodeMs = asrDecodeMs,
            diarizationMs = diarizationMs,
            totalProcessingMs = totalProcessingMs,
            audioDurationMs = audioDurationMs,
            speechDurationMs = stats.speechDurationMs,
            silencePercent = stats.silencePercent,
            speakerCount = stats.speakerCount,
            wordCount = stats.wordCount,
            charCount = stats.charCount,
            segmentCount = stats.segmentCount,
            languagesBreakdown = stats.languagesBreakdown,
            estimatedConfidencePercent = stats.estimatedConfidencePercent,
            speakerTalkTimeSummary = stats.speakerTalkTimeSummary,
            expectedSpeakersRequested = effectiveSettings.expectedSpeakers
        )

        return TranscriptionOutput(run = runEntity, segments = aligned)
    }

    private fun extractSpeechWindows(
        audioPath: String,
        numThreads: Int,
        audioDurationMs: Long
    ): List<SpeechWindow> {
        val vadPath = modelManager.resolveVadModelPath()
        if (vadPath != null) {
            val vadWindows = runCatching {
                extractSpeechWindowsWithSileroVad(audioPath, vadPath, numThreads)
            }.getOrDefault(emptyList())
            if (vadWindows.isNotEmpty()) {
                return vadWindows.flatMap { splitLongWindow(it) }
            }
        }
        return extractFixedWindows(audioDurationMs)
    }

    private fun extractFixedWindows(audioDurationMs: Long, windowMs: Long = 20_000L): List<SpeechWindow> {
        if (audioDurationMs <= 0L) return emptyList()
        val windows = mutableListOf<SpeechWindow>()
        var cursor = 0L
        while (cursor < audioDurationMs) {
            val end = min(cursor + windowMs, audioDurationMs)
            windows.add(SpeechWindow(cursor, end))
            cursor = end
        }
        return windows
    }

    private fun extractSpeechWindowsWithSileroVad(
        audioPath: String,
        vadModelPath: String,
        numThreads: Int
    ): List<SpeechWindow> {
        val sileroConfig = SileroVadModelConfig(
            model = vadModelPath,
            threshold = 0.30f,
            minSilenceDuration = 0.5f,
            minSpeechDuration = 0.20f,
            windowSize = 512,
            maxSpeechDuration = 22.0f
        )
        val vadConfig = VadModelConfig(
            sileroVadModelConfig = sileroConfig,
            sampleRate = WavFileHelper.SAMPLE_RATE,
            numThreads = numThreads.coerceAtMost(2),
            provider = "cpu",
            debug = false
        )
        val vad = Vad(null, vadConfig)
        val windows = mutableListOf<SpeechWindow>()
        try {
            val windowSize = 512
            WavFileHelper.streamFloatChunks(context, audioPath, windowSize) { buf, validLen ->
                val slice = if (validLen == buf.size) buf else buf.copyOf(validLen)
                vad.acceptWaveform(slice)
                while (!vad.empty()) {
                    val seg = vad.front()
                    vad.pop()
                    val startMs = (seg.start * 1000L) / WavFileHelper.SAMPLE_RATE
                    val endMs = ((seg.start + seg.samples.size) * 1000L) / WavFileHelper.SAMPLE_RATE
                    if (endMs > startMs) windows.add(SpeechWindow(startMs, endMs))
                }
            }
            vad.flush()
            while (!vad.empty()) {
                val seg = vad.front()
                vad.pop()
                val startMs = (seg.start * 1000L) / WavFileHelper.SAMPLE_RATE
                val endMs = ((seg.start + seg.samples.size) * 1000L) / WavFileHelper.SAMPLE_RATE
                if (endMs > startMs) windows.add(SpeechWindow(startMs, endMs))
            }
        } finally {
            vad.release()
        }
        return windows
    }

    internal fun buildOfflineRecognizer(
        spec: ModelSpec,
        languageCode: String,
        numThreads: Int
    ): OfflineRecognizer {
        val modelConfig = OfflineModelConfig().apply {
            this.numThreads = numThreads
            this.provider = "cpu"
            this.debug = false
        }

        when (spec.architecture) {
            AsrArchitecture.NEMO_TRANSDUCER -> {
                val files = modelManager.resolveTransducerFiles(spec.id)
                    ?: throw IllegalStateException("Transducer model files incomplete for ${spec.name}")
                modelConfig.transducer = OfflineTransducerModelConfig().apply {
                    encoder = files.encoder
                    decoder = files.decoder
                    joiner = files.joiner
                }
                modelConfig.tokens = files.tokens
                modelConfig.modelType = "nemo_transducer"
            }
            AsrArchitecture.WHISPER -> {
                val files = modelManager.resolveWhisperFiles(spec.id)
                    ?: throw IllegalStateException("Whisper model files incomplete for ${spec.name}")
                val whisperLang = if (languageCode == "auto") "" else languageCode
                modelConfig.whisper = OfflineWhisperModelConfig().apply {
                    encoder = files.encoder
                    decoder = files.decoder
                    language = whisperLang
                    task = "transcribe"
                }
                modelConfig.tokens = files.tokens
            }
            AsrArchitecture.MOONSHINE -> {
                val files = modelManager.resolveMoonshineFiles(spec.id)
                    ?: throw IllegalStateException("Moonshine model files incomplete for ${spec.name}")
                modelConfig.moonshine = OfflineMoonshineModelConfig().apply {
                    preprocessor = files.preprocessor
                    encoder = files.encoder
                    uncachedDecoder = files.uncachedDecoder
                    cachedDecoder = files.cachedDecoder
                }
                modelConfig.tokens = files.tokens
            }
            AsrArchitecture.NONE -> {
                throw IllegalStateException("${spec.name} is not an ASR model")
            }
        }

        val featDim = if (spec.architecture == AsrArchitecture.NEMO_TRANSDUCER) 128 else 80
        val recognizerConfig = OfflineRecognizerConfig().apply {
            featConfig = FeatureConfig(sampleRate = WavFileHelper.SAMPLE_RATE, featureDim = featDim)
            this.modelConfig = modelConfig
            decodingMethod = "greedy_search"
        }
        return OfflineRecognizer(null, recognizerConfig)
    }

    private fun runSpeakerDiarization(
        audioPath: String,
        settings: AppSettings,
        shouldYield: () -> Boolean,
        onProgress: (percent: Int, stage: String) -> Unit
    ): List<DiarizationTurn> {
        val segPath = modelManager.resolveDiarizationSegmentationPath() ?: return emptyList()
        val embPath = modelManager.resolveDiarizationEmbeddingPath() ?: return emptyList()

        val config = OfflineSpeakerDiarizationConfig().apply {
            segmentation = OfflineSpeakerSegmentationModelConfig().apply {
                pyannote = OfflineSpeakerSegmentationPyannoteModelConfig().apply {
                    model = segPath
                }
                numThreads = settings.numThreads.coerceAtMost(4)
                provider = "cpu"
                debug = false
            }
            embedding = SpeakerEmbeddingExtractorConfig(
                model = embPath,
                numThreads = settings.numThreads.coerceAtMost(4),
                debug = false,
                provider = "cpu"
            )
            clustering = FastClusteringConfig().apply {
                numClusters = if (settings.expectedSpeakers > 0) settings.expectedSpeakers else -1
                threshold = 0.55f
                computeConfidence = true
            }
            minDurationOn = 0.2f
            minDurationOff = 0.5f
        }

        val diarizer = OfflineSpeakerDiarization(null, config)
        val turns = mutableListOf<DiarizationTurn>()
        try {
            val totalSamples = WavFileHelper.getTotalSamples(context, audioPath)
            // 20-minute windows keep peak diarization RAM safe (~76 MB PCM) on 1-3h meetings
            val maxWindowSamples = 20L * 60L * WavFileHelper.SAMPLE_RATE
            var offset = 0L
            while (offset < totalSamples) {
                if (shouldYield()) throw TranscriptionYieldedException()
                val windowLen = minOf(maxWindowSamples, totalSamples - offset).toInt()
                val windowSamples = WavFileHelper.readFloatWindow(context, audioPath, offset, windowLen)
                val offsetMs = (offset * 1000L) / WavFileHelper.SAMPLE_RATE

                val segments = diarizer.processWithCallback(
                    samples = windowSamples,
                    callback = { processedChunks, totalChunks, _ ->
                        if (totalChunks > 0) {
                            val sub = processedChunks.toFloat() / totalChunks.toFloat()
                            val pct = 5 + (sub * 28f).toInt().coerceIn(0, 28)
                            onProgress(pct, "Separating speakers (${(sub * 100).toInt()}%)…")
                        }
                        if (shouldYield()) 1 else 0
                    },
                    arg = 0L
                )
                if (shouldYield()) throw TranscriptionYieldedException()

                for (seg in segments) {
                    turns.add(
                        DiarizationTurn(
                            startMs = offsetMs + (seg.start * 1000f).toLong(),
                            endMs = offsetMs + (seg.end * 1000f).toLong(),
                            speaker = seg.speaker,
                            confidence = seg.confidence
                        )
                    )
                }
                offset += windowLen
            }
        } finally {
            diarizer.release()
        }
        return turns
    }

    companion object {
        internal fun buildTurnWindows(
            turns: List<DiarizationTurn>,
            audioDurationMs: Long,
            maxWindowMs: Long = 24_000L,
            mergeGapMs: Long = 800L,
            padMs: Long = 150L
        ): List<SpeechWindow> {
            if (turns.isEmpty()) return emptyList()
            val sorted = turns.sortedBy { it.startMs }
            val merged = mutableListOf<SpeechWindow>()
            for (t in sorted) {
                if (t.endMs <= t.startMs) continue
                val prev = merged.lastOrNull()
                if (prev != null &&
                    prev.speakerHint == t.speaker &&
                    (t.startMs - prev.endMs) <= mergeGapMs &&
                    (max(prev.endMs, t.endMs) - prev.startMs) <= maxWindowMs
                ) {
                    merged[merged.lastIndex] = prev.copy(endMs = max(prev.endMs, t.endMs))
                } else {
                    merged.add(SpeechWindow(t.startMs, t.endMs, t.speaker))
                }
            }

            // Trim overlapping tails between different speakers so shared phrases aren't duplicated
            val trimmed = mutableListOf<SpeechWindow>()
            for (win in merged) {
                val prev = trimmed.lastOrNull()
                if (prev != null && prev.speakerHint != win.speakerHint && win.startMs < prev.endMs) {
                    val clippedPrevEnd = max(prev.startMs + 250L, win.startMs)
                    if (clippedPrevEnd < prev.endMs) {
                        trimmed[trimmed.lastIndex] = prev.copy(endMs = clippedPrevEnd)
                    }
                    if (win.endMs > clippedPrevEnd + 200L) {
                        trimmed.add(win.copy(startMs = max(win.startMs, clippedPrevEnd)))
                    }
                } else {
                    trimmed.add(win)
                }
            }

            val result = mutableListOf<SpeechWindow>()
            for (win in trimmed) {
                val paddedStart = (win.startMs - padMs).coerceAtLeast(0L)
                val paddedEnd = if (audioDurationMs > 0L) {
                    (win.endMs + padMs).coerceAtMost(audioDurationMs)
                } else {
                    win.endMs + padMs
                }
                var cursor = paddedStart
                while (cursor < paddedEnd) {
                    val sliceEnd = min(cursor + maxWindowMs, paddedEnd)
                    if (sliceEnd > cursor) {
                        result.add(SpeechWindow(cursor, sliceEnd, win.speakerHint))
                    }
                    cursor = sliceEnd
                }
            }
            return result
        }

        internal fun splitLongWindow(
            win: SpeechWindow,
            maxDurationMs: Long = 25_000L
        ): List<SpeechWindow> {
            if (win.endMs - win.startMs <= maxDurationMs) return listOf(win)
            val parts = mutableListOf<SpeechWindow>()
            var cursor = win.startMs
            while (cursor < win.endMs) {
                val end = min(cursor + maxDurationMs, win.endMs)
                parts.add(SpeechWindow(cursor, end, win.speakerHint))
                cursor = end
            }
            return parts
        }

        internal fun splitLongChunk(
            chunk: RawSpeechChunk,
            maxDurationMs: Long = 25_000L,
            sampleRate: Int = WavFileHelper.SAMPLE_RATE
        ): List<RawSpeechChunk> {
            val maxSamples = ((maxDurationMs * sampleRate) / 1000L).toInt().coerceAtLeast(sampleRate)
            if (chunk.samples.size <= maxSamples) return listOf(chunk)

            val parts = mutableListOf<RawSpeechChunk>()
            var offset = 0
            while (offset < chunk.samples.size) {
                val end = min(offset + maxSamples, chunk.samples.size)
                val slice = chunk.samples.copyOfRange(offset, end)
                val sliceStartMs = chunk.startMs + (offset * 1000L) / sampleRate
                val sliceEndMs = chunk.startMs + (end * 1000L) / sampleRate
                parts.add(RawSpeechChunk(sliceStartMs, sliceEndMs, slice, chunk.speakerHint))
                offset = end
            }
            return parts
        }

        /**
         * Maps Whisper's unconstrained detected language tag into the user's selected language set.
         * Handles common Indic misclassifications (e.g. Urdu/Nepali/Marathi -> Hindi/Sanskrit;
         * Kannada/Tamil/Malayalam -> Telugu) and falls back to the primary selected language.
         */
        internal fun resolveConstrainedLanguage(
            detectedLang: String,
            allowedLangs: List<String>
        ): String? {
            if (allowedLangs.isEmpty()) return null
            val norm = detectedLang.trim().lowercase()
            if (norm in allowedLangs) return norm

            val indoAryanConfusions = setOf("ur", "pa", "ne", "mr", "gu", "bn", "sd")
            val dravidianConfusions = setOf("kn", "ta", "ml", "si")

            if (norm in indoAryanConfusions) {
                if ("hi" in allowedLangs) return "hi"
                if ("sa" in allowedLangs) return "sa"
            }
            if (norm in dravidianConfusions) {
                if ("te" in allowedLangs) return "te"
            }
            return allowedLangs.first()
        }

        internal fun alignAndMerge(
            meetingId: String,
            runId: String,
            pieces: List<RawTranscriptPiece>,
            turns: List<DiarizationTurn>
        ): List<TranscriptSegmentEntity> {
            val rawEntities = pieces.map { piece ->
                val speaker = if (piece.speakerHint >= 0) {
                    piece.speakerHint
                } else {
                    findBestSpeaker(piece.startMs, piece.endMs, turns)
                }
                TranscriptSegmentEntity(
                    meetingId = meetingId,
                    runId = runId,
                    speakerIndex = speaker,
                    startMs = piece.startMs,
                    endMs = piece.endMs,
                    text = piece.text
                )
            }

            val merged = mutableListOf<TranscriptSegmentEntity>()
            for (seg in rawEntities) {
                val prev = merged.lastOrNull()
                if (prev != null && prev.speakerIndex == seg.speakerIndex && (seg.startMs - prev.endMs) <= 1800L) {
                    merged[merged.lastIndex] = prev.copy(
                        endMs = seg.endMs,
                        text = "${prev.text} ${seg.text}".trim()
                    )
                } else {
                    merged.add(seg)
                }
            }
            return merged
        }

        internal fun findBestSpeaker(startMs: Long, endMs: Long, turns: List<DiarizationTurn>): Int {
            if (turns.isEmpty()) return -1
            val overlapBySpeaker = mutableMapOf<Int, Long>()
            for (turn in turns) {
                val overlapStart = max(startMs, turn.startMs)
                val overlapEnd = min(endMs, turn.endMs)
                if (overlapEnd > overlapStart) {
                    overlapBySpeaker[turn.speaker] = (overlapBySpeaker[turn.speaker] ?: 0L) + (overlapEnd - overlapStart)
                }
            }
            if (overlapBySpeaker.isNotEmpty()) {
                return overlapBySpeaker.maxByOrNull { it.value }!!.key
            }
            val mid = (startMs + endMs) / 2L
            return turns.minByOrNull { turn ->
                when {
                    mid < turn.startMs -> turn.startMs - mid
                    mid > turn.endMs -> mid - turn.endMs
                    else -> 0L
                }
            }?.speaker ?: -1
        }
    }
}
