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

private data class RawSpeechChunk(
    val startMs: Long,
    val endMs: Long,
    val samples: FloatArray
)

internal data class DiarizationTurn(
    val startMs: Long,
    val endMs: Long,
    val speaker: Int,
    val confidence: Float = 0f
)

internal data class RawTranscriptPiece(
    val startMs: Long,
    val endMs: Long,
    val text: String
)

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

        val effectiveLanguage = if (modelSpec.supportsLanguageSelection) {
            overrideLanguage ?: settings.transcriptionLanguage
        } else {
            modelSpec.languages.firstOrNull() ?: "English"
        }

        onProgress(5, "Detecting speech segments…")
        val vadStart = System.currentTimeMillis()
        val speechChunks = extractSpeechChunks(audioPath, settings.numThreads)
        val vadMs = System.currentTimeMillis() - vadStart

        if (speechChunks.isEmpty()) {
            val totalMs = System.currentTimeMillis() - totalStartMs
            val emptyRun = TranscriptRunEntity(
                runId = runId,
                meetingId = meetingId,
                createdAtMs = System.currentTimeMillis(),
                modelId = modelSpec.id,
                modelName = modelSpec.name,
                languageRequested = effectiveLanguage,
                isLivePass = false,
                vadMs = vadMs,
                totalProcessingMs = totalMs,
                audioDurationMs = audioDurationMs,
                silencePercent = 100f
            )
            return TranscriptionOutput(run = emptyRun, segments = emptyList())
        }

        onProgress(15, "Loading ${modelSpec.name}…")
        val loadStart = System.currentTimeMillis()
        val recognizer = buildOfflineRecognizer(modelSpec, effectiveLanguage, settings.numThreads)
        val modelLoadMs = System.currentTimeMillis() - loadStart

        val rawPieces = mutableListOf<RawTranscriptPiece>()
        val detectedLangs = mutableListOf<String>()
        val decodeStart = System.currentTimeMillis()

        try {
            val total = speechChunks.size
            for ((index, chunk) in speechChunks.withIndex()) {
                val pct = 15 + ((index.toFloat() / total) * 55f).toInt()
                onProgress(pct, "Transcribing speech (${index + 1}/$total)…")

                val stream = recognizer.createStream()
                try {
                    stream.acceptWaveform(chunk.samples, WavFileHelper.SAMPLE_RATE)
                    recognizer.decode(stream)
                    val result = recognizer.getResult(stream)
                    val text = result.text.trim()
                    if (result.lang.isNotBlank()) {
                        detectedLangs.add(result.lang)
                    }
                    if (text.isNotEmpty()) {
                        rawPieces.add(RawTranscriptPiece(chunk.startMs, chunk.endMs, text))
                    }
                } finally {
                    stream.release()
                }
            }
        } finally {
            recognizer.release()
        }
        val asrDecodeMs = System.currentTimeMillis() - decodeStart

        var diarizationMs = 0L
        val diarizationTurns = if (settings.enableDiarization && modelManager.isDiarizationReady()) {
            onProgress(72, "Separating speakers (diarization)…")
            val diarStart = System.currentTimeMillis()
            val turns = runSpeakerDiarization(audioPath, settings) { pct, stage ->
                kotlinx.coroutines.runBlocking { onProgress(pct, stage) }
            }
            diarizationMs = System.currentTimeMillis() - diarStart
            turns
        } else {
            emptyList()
        }

        onProgress(95, "Aligning speakers & computing stats…")
        val aligned = alignAndMerge(meetingId, runId, rawPieces, diarizationTurns)
        val totalProcessingMs = System.currentTimeMillis() - totalStartMs

        val stats = TranscriptStatsAnalyzer.analyze(
            segments = aligned,
            audioDurationMs = audioDurationMs,
            detectedLangTags = detectedLangs,
            diarizationConfidences = diarizationTurns.map { it.confidence },
            fallbackLanguage = effectiveLanguage
        )

        val runEntity = TranscriptRunEntity(
            runId = runId,
            meetingId = meetingId,
            createdAtMs = System.currentTimeMillis(),
            modelId = modelSpec.id,
            modelName = modelSpec.name,
            languageRequested = effectiveLanguage,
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
            speakerTalkTimeSummary = stats.speakerTalkTimeSummary
        )

        return TranscriptionOutput(run = runEntity, segments = aligned)
    }

    private fun extractSpeechChunks(audioPath: String, numThreads: Int): List<RawSpeechChunk> {
        val vadPath = modelManager.resolveVadModelPath()
        if (vadPath != null) {
            val vadChunks = runCatching {
                extractSpeechChunksWithSileroVad(audioPath, vadPath, numThreads)
            }.getOrDefault(emptyList())
            if (vadChunks.isNotEmpty()) return vadChunks
        }
        return extractFixedWindowChunks(audioPath)
    }

    private fun extractFixedWindowChunks(audioPath: String): List<RawSpeechChunk> {
        val totalSamples = WavFileHelper.getTotalSamples(context, audioPath)
        val sliceSamples = 20 * WavFileHelper.SAMPLE_RATE
        val chunks = mutableListOf<RawSpeechChunk>()
        var offset = 0L
        while (offset < totalSamples) {
            val samples = WavFileHelper.readFloatWindow(context, audioPath, offset, sliceSamples)
            if (samples.isNotEmpty()) {
                val startMs = (offset * 1000L) / WavFileHelper.SAMPLE_RATE
                val endMs = ((offset + samples.size) * 1000L) / WavFileHelper.SAMPLE_RATE
                chunks.add(RawSpeechChunk(startMs, endMs, samples))
            }
            offset += sliceSamples
        }
        return chunks
    }

    private fun extractSpeechChunksWithSileroVad(
        audioPath: String,
        vadModelPath: String,
        numThreads: Int
    ): List<RawSpeechChunk> {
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
        val chunks = mutableListOf<RawSpeechChunk>()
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
                    chunks.add(RawSpeechChunk(startMs, endMs, seg.samples))
                }
            }
            vad.flush()
            while (!vad.empty()) {
                val seg = vad.front()
                vad.pop()
                val startMs = (seg.start * 1000L) / WavFileHelper.SAMPLE_RATE
                val endMs = ((seg.start + seg.samples.size) * 1000L) / WavFileHelper.SAMPLE_RATE
                chunks.add(RawSpeechChunk(startMs, endMs, seg.samples))
            }
        } finally {
            vad.release()
        }
        return chunks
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
            val maxWindowSamples = 35L * 60L * WavFileHelper.SAMPLE_RATE
            var offset = 0L
            while (offset < totalSamples) {
                val windowLen = minOf(maxWindowSamples, totalSamples - offset).toInt()
                val windowSamples = WavFileHelper.readFloatWindow(context, audioPath, offset, windowLen)
                val offsetMs = (offset * 1000L) / WavFileHelper.SAMPLE_RATE

                val segments = diarizer.processWithCallback(
                    samples = windowSamples,
                    callback = { processedChunks, totalChunks, _ ->
                        if (totalChunks > 0) {
                            val sub = processedChunks.toFloat() / totalChunks.toFloat()
                            val pct = 72 + (sub * 22f).toInt().coerceIn(0, 22)
                            onProgress(pct, "Separating speakers (${(sub * 100).toInt()}%)…")
                        }
                        0
                    },
                    arg = 0L
                )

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
        internal fun alignAndMerge(
            meetingId: String,
            runId: String,
            pieces: List<RawTranscriptPiece>,
            turns: List<DiarizationTurn>
        ): List<TranscriptSegmentEntity> {
            val rawEntities = pieces.map { piece ->
                val speaker = findBestSpeaker(piece.startMs, piece.endMs, turns)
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
