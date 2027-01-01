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

enum class DownloadFormat {
    TAR_BZ2,
    SINGLE_ONNX
}

data class ModelSpec(
    val id: String,
    val name: String,
    val subtitle: String,
    val description: String,
    val category: ModelCategory,
    val architecture: AsrArchitecture,
    val downloadUrl: String,
    val format: DownloadFormat,
    val approxSizeMb: Int,
    val license: String,
    val languages: List<String>,
    val supportsLanguageSelection: Boolean = false,
    val singleFileName: String? = null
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
            downloadUrl = "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/sherpa-onnx-nemo-parakeet-tdt-0.6b-v2-int8.tar.bz2",
            format = DownloadFormat.TAR_BZ2,
            approxSizeMb = 460,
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
            downloadUrl = "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/sherpa-onnx-moonshine-base-en-int8.tar.bz2",
            format = DownloadFormat.TAR_BZ2,
            approxSizeMb = 239,
            license = "MIT",
            languages = listOf("English")
        ),

        // --- Multilingual & Indian Languages (English, Hindi, Telugu, Sanskrit) ---
        ModelSpec(
            id = "whisper-large-v3-turbo",
            name = "Whisper Large-v3 Turbo (INT8)",
            subtitle = "Best for Hindi, Telugu, Sanskrit & English",
            description = "OpenAI's fast multilingual Whisper Large-v3 Turbo quantized to INT8. Supports English, Hindi, Telugu, Sanskrit, and 95+ languages.",
            category = ModelCategory.ASR_MULTILINGUAL_INDIC,
            architecture = AsrArchitecture.WHISPER,
            downloadUrl = "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/sherpa-onnx-whisper-turbo.tar.bz2",
            format = DownloadFormat.TAR_BZ2,
            approxSizeMb = 538,
            license = "MIT",
            languages = listOf("English", "Hindi", "Telugu", "Sanskrit", "95+ more"),
            supportsLanguageSelection = true
        ),
        ModelSpec(
            id = "whisper-small",
            name = "Whisper Small (INT8)",
            subtitle = "Balanced Multilingual & Indian Languages",
            description = "Solid multilingual accuracy for English, Hindi, Telugu, and Sanskrit with lower RAM usage than Large-v3 Turbo.",
            category = ModelCategory.ASR_MULTILINGUAL_INDIC,
            architecture = AsrArchitecture.WHISPER,
            downloadUrl = "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/sherpa-onnx-whisper-small.tar.bz2",
            format = DownloadFormat.TAR_BZ2,
            approxSizeMb = 610,
            license = "MIT",
            languages = listOf("English", "Hindi", "Telugu", "Sanskrit", "95+ more"),
            supportsLanguageSelection = true
        ),
        ModelSpec(
            id = "whisper-base",
            name = "Whisper Base (INT8)",
            subtitle = "Compact Multilingual",
            description = "Small multilingual Whisper checkpoint (~198 MB) for faster transcription on constrained devices.",
            category = ModelCategory.ASR_MULTILINGUAL_INDIC,
            architecture = AsrArchitecture.WHISPER,
            downloadUrl = "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/sherpa-onnx-whisper-base.tar.bz2",
            format = DownloadFormat.TAR_BZ2,
            approxSizeMb = 198,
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
            downloadUrl = "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/sherpa-onnx-nemo-parakeet-tdt-0.6b-v3-int8.tar.bz2",
            format = DownloadFormat.TAR_BZ2,
            approxSizeMb = 465,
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
            downloadUrl = "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/silero_vad.onnx",
            format = DownloadFormat.SINGLE_ONNX,
            approxSizeMb = 1,
            license = "MIT",
            languages = listOf("Language-agnostic"),
            singleFileName = "silero_vad.onnx"
        ),
        ModelSpec(
            id = DIARIZATION_SEG_MODEL_ID,
            name = "Pyannote Segmentation 3.0",
            subtitle = "Speaker Diarization • Turn Detection",
            description = "Detects when different speakers start and stop talking in a meeting.",
            category = ModelCategory.PIPELINE_DIARIZATION,
            architecture = AsrArchitecture.NONE,
            downloadUrl = "https://github.com/k2-fsa/sherpa-onnx/releases/download/speaker-segmentation-models/sherpa-onnx-pyannote-segmentation-3-0.tar.bz2",
            format = DownloadFormat.TAR_BZ2,
            approxSizeMb = 7,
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
            downloadUrl = "https://github.com/k2-fsa/sherpa-onnx/releases/download/speaker-recongition-models/3dspeaker_speech_eres2net_sv_en_voxceleb_16k.onnx",
            format = DownloadFormat.SINGLE_ONNX,
            approxSizeMb = 25,
            license = "Apache-2.0",
            languages = listOf("Language-agnostic"),
            singleFileName = "3dspeaker_speech_eres2net_sv_en_voxceleb_16k.onnx"
        )
    )

    fun findById(id: String): ModelSpec? = allModels.find { it.id == id }
    fun asrModels(): List<ModelSpec> = allModels.filter {
        it.category == ModelCategory.ASR_ENGLISH || it.category == ModelCategory.ASR_MULTILINGUAL_INDIC
    }
}
