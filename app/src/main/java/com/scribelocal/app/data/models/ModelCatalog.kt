package com.scribelocal.app.data.models

enum class ModelCategory {
    ASR_ENGLISH,
    ASR_MULTILINGUAL_INDIC,
    PIPELINE_VAD,
    PIPELINE_DIARIZATION
}

enum class AsrArchitecture {
    NEMO_TRANSDUCER,
    WHISPER,
    MOONSHINE,
    NONE
}

data class ModelFileSpec(
    val fileName: String,
    val url: String
)

data class ModelSpec(
    val id: String,
    val name: String,
    val subtitle: String,
    val description: String,
    val category: ModelCategory,
    val architecture: AsrArchitecture,
    val files: List<ModelFileSpec>,
    val approxSizeMb: Int,
    val license: String,
    val languages: List<String>,
    val supportsLanguageSelection: Boolean = false
)

data class LanguageOption(
    val code: String,
    val displayName: String,
    val nativeName: String
)

object ModelCatalog {

    const val DEFAULT_ASR_MODEL_ID = "parakeet-tdt-0.6b-v2-int8"
    const val VAD_MODEL_ID = "silero-vad"
    const val DIARIZATION_SEG_MODEL_ID = "pyannote-segmentation-3-0"
    const val DIARIZATION_EMB_MODEL_ID = "3dspeaker-eres2net-en"

    private fun hf(repo: String, file: String): ModelFileSpec =
        ModelFileSpec(
            fileName = file,
            url = "https://huggingface.co/$repo/resolve/main/$file"
        )

    val supportedLanguages = listOf(
        LanguageOption("en", "English", "English"),
        LanguageOption("auto", "Auto-detect", "Multilingual"),
        LanguageOption("hi", "Hindi", "हिन्दी"),
        LanguageOption("te", "Telugu", "తెలుగు"),
        LanguageOption("sa", "Sanskrit", "संस्कृतम्")
    )

    val allModels: List<ModelSpec> = listOf(
        // --- Primary English ASR ---
        ModelSpec(
            id = DEFAULT_ASR_MODEL_ID,
            name = "NVIDIA Parakeet TDT 0.6B v2",
            subtitle = "Recommended • Highest English Accuracy",
            description = "600M-parameter FastConformer-TDT (INT8) with built-in punctuation & capitalization. Fast and accurate for long English meetings.",
            category = ModelCategory.ASR_ENGLISH,
            architecture = AsrArchitecture.NEMO_TRANSDUCER,
            files = listOf(
                hf("csukuangfj/sherpa-onnx-nemo-parakeet-tdt-0.6b-v2-int8", "encoder.int8.onnx"),
                hf("csukuangfj/sherpa-onnx-nemo-parakeet-tdt-0.6b-v2-int8", "decoder.int8.onnx"),
                hf("csukuangfj/sherpa-onnx-nemo-parakeet-tdt-0.6b-v2-int8", "joiner.int8.onnx"),
                hf("csukuangfj/sherpa-onnx-nemo-parakeet-tdt-0.6b-v2-int8", "tokens.txt")
            ),
            approxSizeMb = 631,
            license = "CC-BY-4.0",
            languages = listOf("English")
        ),
        ModelSpec(
            id = "moonshine-base-en-int8",
            name = "Moonshine Base (English)",
            subtitle = "Lightweight & Fast English",
            description = "Edge-optimized INT8 English ASR model. Smaller download and lower memory footprint for older or mid-range phones.",
            category = ModelCategory.ASR_ENGLISH,
            architecture = AsrArchitecture.MOONSHINE,
            files = listOf(
                hf("csukuangfj/sherpa-onnx-moonshine-base-en-int8", "preprocess.onnx"),
                hf("csukuangfj/sherpa-onnx-moonshine-base-en-int8", "encode.int8.onnx"),
                hf("csukuangfj/sherpa-onnx-moonshine-base-en-int8", "uncached_decode.int8.onnx"),
                hf("csukuangfj/sherpa-onnx-moonshine-base-en-int8", "cached_decode.int8.onnx"),
                hf("csukuangfj/sherpa-onnx-moonshine-base-en-int8", "tokens.txt")
            ),
            approxSizeMb = 274,
            license = "MIT",
            languages = listOf("English")
        ),

        // --- Multilingual & Indian Languages (English, Hindi, Telugu, Sanskrit) ---
        ModelSpec(
            id = "whisper-small",
            name = "Whisper Small (INT8)",
            subtitle = "Recommended Multilingual • Hindi, Telugu, Sanskrit & English",
            description = "Balanced INT8 multilingual Whisper model with strong accuracy for English, Hindi, Telugu, and Sanskrit.",
            category = ModelCategory.ASR_MULTILINGUAL_INDIC,
            architecture = AsrArchitecture.WHISPER,
            files = listOf(
                hf("csukuangfj/sherpa-onnx-whisper-small", "small-encoder.int8.onnx"),
                hf("csukuangfj/sherpa-onnx-whisper-small", "small-decoder.int8.onnx"),
                hf("csukuangfj/sherpa-onnx-whisper-small", "small-tokens.txt")
            ),
            approxSizeMb = 358,
            license = "MIT",
            languages = listOf("English", "Hindi", "Telugu", "Sanskrit", "95+ more"),
            supportsLanguageSelection = true
        ),
        ModelSpec(
            id = "whisper-large-v3-turbo",
            name = "Whisper Large-v3 Turbo (INT8)",
            subtitle = "Highest Accuracy Multilingual & Indian Languages",
            description = "OpenAI's top-accuracy Whisper Large-v3 Turbo (INT8). Best for Hindi, Telugu, Sanskrit, English, and 95+ languages.",
            category = ModelCategory.ASR_MULTILINGUAL_INDIC,
            architecture = AsrArchitecture.WHISPER,
            files = listOf(
                hf("csukuangfj/sherpa-onnx-whisper-turbo", "turbo-encoder.int8.onnx"),
                hf("csukuangfj/sherpa-onnx-whisper-turbo", "turbo-decoder.int8.onnx"),
                hf("csukuangfj/sherpa-onnx-whisper-turbo", "turbo-tokens.txt")
            ),
            approxSizeMb = 989,
            license = "MIT",
            languages = listOf("English", "Hindi", "Telugu", "Sanskrit", "95+ more"),
            supportsLanguageSelection = true
        ),
        ModelSpec(
            id = "whisper-base",
            name = "Whisper Base (INT8)",
            subtitle = "Compact & Fast Multilingual",
            description = "Lightweight multilingual Whisper checkpoint (~153 MB) for faster transcription on constrained devices.",
            category = ModelCategory.ASR_MULTILINGUAL_INDIC,
            architecture = AsrArchitecture.WHISPER,
            files = listOf(
                hf("csukuangfj/sherpa-onnx-whisper-base", "base-encoder.int8.onnx"),
                hf("csukuangfj/sherpa-onnx-whisper-base", "base-decoder.int8.onnx"),
                hf("csukuangfj/sherpa-onnx-whisper-base", "base-tokens.txt")
            ),
            approxSizeMb = 153,
            license = "MIT",
            languages = listOf("English", "Hindi", "Telugu", "Sanskrit", "95+ more"),
            supportsLanguageSelection = true
        ),
        ModelSpec(
            id = "parakeet-tdt-0.6b-v3-int8",
            name = "NVIDIA Parakeet TDT 0.6B v3",
            subtitle = "25 European Languages (Auto-detect)",
            description = "Multilingual Parakeet TDT (INT8) supporting English plus 24 European languages with automatic language detection.",
            category = ModelCategory.ASR_MULTILINGUAL_INDIC,
            architecture = AsrArchitecture.NEMO_TRANSDUCER,
            files = listOf(
                hf("csukuangfj/sherpa-onnx-nemo-parakeet-tdt-0.6b-v3-int8", "encoder.int8.onnx"),
                hf("csukuangfj/sherpa-onnx-nemo-parakeet-tdt-0.6b-v3-int8", "decoder.int8.onnx"),
                hf("csukuangfj/sherpa-onnx-nemo-parakeet-tdt-0.6b-v3-int8", "joiner.int8.onnx"),
                hf("csukuangfj/sherpa-onnx-nemo-parakeet-tdt-0.6b-v3-int8", "tokens.txt")
            ),
            approxSizeMb = 640,
            license = "CC-BY-4.0",
            languages = listOf("English", "24 EU languages")
        ),

        // --- Pipeline Essentials (VAD & Speaker Diarization) ---
        ModelSpec(
            id = VAD_MODEL_ID,
            name = "Silero VAD",
            subtitle = "Required • Speech Detection for Long Audio",
            description = "Tiny neural voice activity detector that splits multi-hour meetings into clean speech segments and skips silence.",
            category = ModelCategory.PIPELINE_VAD,
            architecture = AsrArchitecture.NONE,
            files = listOf(
                hf("csukuangfj/vad", "silero_vad.onnx")
            ),
            approxSizeMb = 2,
            license = "MIT",
            languages = listOf("Language-agnostic")
        ),
        ModelSpec(
            id = DIARIZATION_SEG_MODEL_ID,
            name = "Pyannote Segmentation 3.0 (INT8)",
            subtitle = "Speaker Diarization • Turn Detection",
            description = "Detects when different speakers start and stop talking in a meeting.",
            category = ModelCategory.PIPELINE_DIARIZATION,
            architecture = AsrArchitecture.NONE,
            files = listOf(
                hf("csukuangfj/sherpa-onnx-pyannote-segmentation-3-0", "model.int8.onnx")
            ),
            approxSizeMb = 2,
            license = "MIT",
            languages = listOf("Language-agnostic")
        ),
        ModelSpec(
            id = DIARIZATION_EMB_MODEL_ID,
            name = "3D-Speaker ERes2Net (16k)",
            subtitle = "Speaker Diarization • Voice Identification",
            description = "Extracts voice embeddings to cluster and separate individual speakers throughout long meetings.",
            category = ModelCategory.PIPELINE_DIARIZATION,
            architecture = AsrArchitecture.NONE,
            files = listOf(
                hf("csukuangfj/speaker-embedding-models", "3dspeaker_speech_eres2net_sv_en_voxceleb_16k.onnx")
            ),
            approxSizeMb = 25,
            license = "Apache-2.0",
            languages = listOf("Language-agnostic")
        )
    )

    fun findById(id: String): ModelSpec? = allModels.find { it.id == id }
    fun asrModels(): List<ModelSpec> = allModels.filter {
        it.category == ModelCategory.ASR_ENGLISH || it.category == ModelCategory.ASR_MULTILINGUAL_INDIC
    }

    enum class DeviceMemoryTier(val key: String, val label: String) {
        LOW("low", "Compact (< 6 GB RAM)"),
        STANDARD("standard", "Balanced (6–10 GB RAM)"),
        HIGH("high", "High-Memory (10+ GB RAM)");

        companion object {
            fun fromKey(key: String?): DeviceMemoryTier? = entries.find { it.key == key }
        }
    }

    fun classifyMemoryTier(totalRamBytes: Long): DeviceMemoryTier {
        val gb = totalRamBytes / (1024.0 * 1024.0 * 1024.0)
        return when {
            gb >= 9.5 -> DeviceMemoryTier.HIGH
            gb >= 5.5 -> DeviceMemoryTier.STANDARD
            else -> DeviceMemoryTier.LOW
        }
    }

    /**
     * Ordered list of recommended models to auto-download in the background for a language & RAM tier:
     * 1. Pipeline pack (~29 MB: Silero VAD + Pyannote + 3D-Speaker)
     * 2. Fast live-caption model (Moonshine Base EN or Whisper Base)
     * 3. High-accuracy background polish model (Parakeet v2 / Whisper Small / Whisper Large-v3 Turbo)
     */
    fun recommendedModelIdsForLanguage(
        languageCode: String,
        tier: DeviceMemoryTier = DeviceMemoryTier.STANDARD
    ): List<String> {
        val pipeline = listOf(VAD_MODEL_ID, DIARIZATION_SEG_MODEL_ID, DIARIZATION_EMB_MODEL_ID)
        val isEnglish = languageCode.lowercase() in setOf("en", "english")
        val asr = if (isEnglish) {
            when (tier) {
                DeviceMemoryTier.LOW -> listOf("moonshine-base-en-int8")
                DeviceMemoryTier.STANDARD, DeviceMemoryTier.HIGH -> listOf("moonshine-base-en-int8", DEFAULT_ASR_MODEL_ID)
            }
        } else {
            when (tier) {
                DeviceMemoryTier.LOW -> listOf("whisper-base")
                DeviceMemoryTier.STANDARD -> listOf("whisper-base", "whisper-small")
                DeviceMemoryTier.HIGH -> listOf("whisper-base", "whisper-large-v3-turbo")
            }
        }
        return pipeline + asr
    }

    fun defaultActiveModelIdForLanguage(
        languageCode: String,
        tier: DeviceMemoryTier = DeviceMemoryTier.STANDARD
    ): String {
        val isEnglish = languageCode.lowercase() in setOf("en", "english")
        return if (isEnglish) {
            when (tier) {
                DeviceMemoryTier.LOW -> "moonshine-base-en-int8"
                DeviceMemoryTier.STANDARD, DeviceMemoryTier.HIGH -> DEFAULT_ASR_MODEL_ID
            }
        } else {
            when (tier) {
                DeviceMemoryTier.LOW -> "whisper-base"
                DeviceMemoryTier.STANDARD -> "whisper-small"
                DeviceMemoryTier.HIGH -> "whisper-large-v3-turbo"
            }
        }
    }
}
