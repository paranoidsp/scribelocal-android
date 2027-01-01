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
import com.scribelocal.app.data.db.TranscriptSegmentEntity
import com.scribelocal.app.data.models.AsrArchitecture
import com.scribelocal.app.data.models.ModelCatalog
import com.scribelocal.app.data.models.ModelManager
import com.scribelocal.app.data.models.ModelSpec
import com.scribelocal.app.data.settings.AppSettings
import java.io.File
import kotlin.math.max
import kotlin.math.min

data class TranscriptionOutput(
    val segments: List<TranscriptSegmentEntity>,
    val speakerCount: Int,
    val modelName: String,
    val languageUsed: String
)

private data class RawSpeechChunk(
    val startMs: Long,
    val endMs: Long,
    val samples: FloatArray
)

private data class DiarizationTurn(
    val startMs: Long,
    val endMs: Long,
    val speaker: Int
)

private data class RawTranscriptPiece(
    val startMs: Long,
    val endMs: Long,
    val text: String
)

class LocalTranscriptionEngine(private val modelManager: ModelManager) {

    suspend fun transcribeAndDiarize(
        meetingId: String,
        audioFile: File,
        settings: AppSettings,
        overrideModelId: String? = null,
        overrideLanguage: String? = null,
        onProgress: suspend (percent: Int, stage: String) -> Unit
    ): TranscriptionOutput {
        if (!audioFile.exists() || audioFile.length() <= WavFileHelper.HEADER_SIZE) {
            throw IllegalStateException("Audio file is missing or empty.")
        }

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
        val speechChunks = extractSpeechChunks(audioFile, settings.numThreads)
        if (speechChunks.isEmpty()) {
            return TranscriptionOutput(
                segments = emptyList(),
                speakerCount = 0,
                modelName = modelSpec.name,
                languageUsed = effectiveLanguage
            )
        }

        onProgress(15, "Loading ${modelSpec.name}…")
        val recognizer = buildOfflineRecognizer(modelSpec, effectiveLanguage, settings.numThreads)
        val rawPieces = mutableListOf<RawTranscriptPiece>()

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

        val diarizationTurns = if (settings.enableDiarization && modelManager.isDiarizationReady()) {
            onProgress(72, "Separating speakers (diarization)…")
            runSpeakerDiarization(audioFile, settings) { pct, stage ->
                kotlinx.coroutines.runBlocking { onProgress(pct, stage) }
            }
        } else {
            emptyList()
        }

        onProgress(95, "Aligning speakers & saving transcript…")
        val aligned = alignAndMerge(meetingId, rawPieces, diarizationTurns)
        val uniqueSpeakers = aligned.map { it.speakerIndex }.filter { it >= 0 }.distinct().size

        return TranscriptionOutput(
            segments = aligned,
            speakerCount = uniqueSpeakers,
            modelName = modelSpec.name,
            languageUsed = effectiveLanguage
        )
    }

    private fun extractSpeechChunks(audioFile: File, numThreads: Int): List<RawSpeechChunk> {
        val vadPath = modelManager.resolveVadModelPath()
        if (vadPath != null) {
            val vadChunks = runCatching {
                extractSpeechChunksWithSileroVad(audioFile, vadPath, numThreads)
            }.getOrDefault(emptyList())
            if (vadChunks.isNotEmpty()) return vadChunks
        }
        // Fallback: fixed 20-second slices when Silero VAD isn't downloaded or misses quiet room audio
        return extractFixedWindowChunks(audioFile)
    }

    private fun extractFixedWindowChunks(audioFile: File): List<RawSpeechChunk> {
        val totalSamples = WavFileHelper.getTotalSamples(audioFile)
        val sliceSamples = 20 * WavFileHelper.SAMPLE_RATE
        val chunks = mutableListOf<RawSpeechChunk>()
        var offset = 0L
        while (offset < totalSamples) {
            val samples = WavFileHelper.readFloatWindow(audioFile, offset, sliceSamples)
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
        audioFile: File,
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
            WavFileHelper.streamFloatChunks(audioFile, windowSize) { buf, validLen ->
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
        audioFile: File,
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
            }
            minDurationOn = 0.2f
            minDurationOff = 0.5f
        }

        val diarizer = OfflineSpeakerDiarization(null, config)
        val turns = mutableListOf<DiarizationTurn>()
        try {
            val totalSamples = WavFileHelper.getTotalSamples(audioFile)
            // Process in windows of up to 35 minutes (~134 MB float array) so 2-3 hour meetings stay RAM-safe
            val maxWindowSamples = 35L * 60L * WavFileHelper.SAMPLE_RATE
            var offset = 0L
            while (offset < totalSamples) {
                val windowLen = minOf(maxWindowSamples, totalSamples - offset).toInt()
                val windowSamples = WavFileHelper.readFloatWindow(audioFile, offset, windowLen)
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
                            speaker = seg.speaker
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

    private fun alignAndMerge(
        meetingId: String,
        pieces: List<RawTranscriptPiece>,
        turns: List<DiarizationTurn>
    ): List<TranscriptSegmentEntity> {
        val rawEntities = pieces.map { piece ->
            val speaker = findBestSpeaker(piece.startMs, piece.endMs, turns)
            TranscriptSegmentEntity(
                meetingId = meetingId,
                speakerIndex = speaker,
                startMs = piece.startMs,
                endMs = piece.endMs,
                text = piece.text
            )
        }

        // Merge consecutive segments spoken by the same speaker when gap < 1.8s for readability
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

    private fun findBestSpeaker(startMs: Long, endMs: Long, turns: List<DiarizationTurn>): Int {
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
        // Fallback to nearest turn if slight boundary mismatch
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
