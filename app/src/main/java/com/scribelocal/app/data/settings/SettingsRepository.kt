package com.scribelocal.app.data.settings

import android.app.ActivityManager
import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.scribelocal.app.data.models.ModelCatalog
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

private val Context.dataStore: DataStore<Preferences> by preferencesDataStore(name = "scribelocal_prefs")

data class AppSettings(
    val activeAsrModelId: String = ModelCatalog.DEFAULT_ASR_MODEL_ID,
    val transcriptionLanguage: String = "en", // single ("en") or comma-separated ("en,te") or "auto"
    val memoryProfile: String = "auto", // "auto", "low", "standard", "high"
    val effectiveMemoryTier: ModelCatalog.DeviceMemoryTier = ModelCatalog.DeviceMemoryTier.STANDARD,
    val enableLiveTranscript: Boolean = true,
    val enableDiarization: Boolean = true,
    val expectedSpeakers: Int = 0, // 0 = auto-detect
    val autoTranscribeAfterRecording: Boolean = true,
    val numThreads: Int = 4,
    val enableAdvancedStats: Boolean = false
) {
    val selectedLanguages: List<String>
        get() = parseLanguageList(transcriptionLanguage)

    companion object {
        fun parseLanguageList(raw: String?): List<String> {
            if (raw.isNullOrBlank() || raw == "auto") return emptyList()
            return raw.split(",").map { it.trim().lowercase() }.filter { it.isNotEmpty() && it != "auto" }.distinct()
        }

        fun formatLanguageSummary(raw: String?): String {
            val langs = parseLanguageList(raw)
            if (langs.isEmpty()) return "Auto (all)"
            return langs.joinToString(" + ") { code ->
                when (code) {
                    "en" -> "English"
                    "hi" -> "Hindi"
                    "te" -> "Telugu"
                    "sa" -> "Sanskrit"
                    else -> code.uppercase()
                }
            }
        }
    }
}

class SettingsRepository(private val context: Context) {

    private object Keys {
        val ACTIVE_ASR_MODEL_ID = stringPreferencesKey("active_asr_model_id")
        val TRANSCRIPTION_LANGUAGE = stringPreferencesKey("transcription_language")
        val MEMORY_PROFILE = stringPreferencesKey("memory_profile")
        val ENABLE_LIVE_TRANSCRIPT = booleanPreferencesKey("enable_live_transcript")
        val ENABLE_DIARIZATION = booleanPreferencesKey("enable_diarization")
        val EXPECTED_SPEAKERS = intPreferencesKey("expected_speakers")
        val AUTO_TRANSCRIBE = booleanPreferencesKey("auto_transcribe")
        val NUM_THREADS = intPreferencesKey("num_threads")
        val ENABLE_ADVANCED_STATS = booleanPreferencesKey("enable_advanced_stats")
    }

    val detectedTotalRamBytes: Long by lazy {
        runCatching {
            val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
            val memInfo = ActivityManager.MemoryInfo()
            am?.getMemoryInfo(memInfo)
            memInfo.totalMem
        }.getOrDefault(6L * 1024L * 1024L * 1024L)
    }

    val detectedMemoryTier: ModelCatalog.DeviceMemoryTier by lazy {
        ModelCatalog.classifyMemoryTier(detectedTotalRamBytes)
    }

    val settingsFlow: Flow<AppSettings> = context.dataStore.data.map { prefs ->
        val profile = prefs[Keys.MEMORY_PROFILE] ?: "auto"
        val effectiveTier = ModelCatalog.DeviceMemoryTier.fromKey(profile) ?: detectedMemoryTier
        val lang = prefs[Keys.TRANSCRIPTION_LANGUAGE] ?: "en"
        val defaultModel = ModelCatalog.defaultActiveModelIdForLanguage(lang, effectiveTier)
        val cpuCap = if (effectiveTier == ModelCatalog.DeviceMemoryTier.LOW) 2 else 4
        val defaultThreads = Runtime.getRuntime().availableProcessors().coerceIn(2, cpuCap)

        AppSettings(
            activeAsrModelId = prefs[Keys.ACTIVE_ASR_MODEL_ID] ?: defaultModel,
            transcriptionLanguage = lang,
            memoryProfile = profile,
            effectiveMemoryTier = effectiveTier,
            enableLiveTranscript = prefs[Keys.ENABLE_LIVE_TRANSCRIPT] ?: true,
            enableDiarization = prefs[Keys.ENABLE_DIARIZATION] ?: true,
            expectedSpeakers = prefs[Keys.EXPECTED_SPEAKERS] ?: 0,
            autoTranscribeAfterRecording = prefs[Keys.AUTO_TRANSCRIBE] ?: true,
            numThreads = prefs[Keys.NUM_THREADS] ?: defaultThreads,
            enableAdvancedStats = prefs[Keys.ENABLE_ADVANCED_STATS] ?: false
        )
    }

    suspend fun getSettings(): AppSettings = settingsFlow.first()

    suspend fun setActiveAsrModel(modelId: String) {
        context.dataStore.edit { it[Keys.ACTIVE_ASR_MODEL_ID] = modelId }
    }

    suspend fun setTranscriptionLanguage(languageCode: String) {
        context.dataStore.edit { it[Keys.TRANSCRIPTION_LANGUAGE] = languageCode }
    }

    suspend fun setMemoryProfile(profile: String) {
        context.dataStore.edit { it[Keys.MEMORY_PROFILE] = profile }
    }

    suspend fun resetModelSettingsToDefaults() {
        context.dataStore.edit { prefs ->
            prefs.remove(Keys.ACTIVE_ASR_MODEL_ID)
            prefs.remove(Keys.MEMORY_PROFILE)
            prefs.remove(Keys.NUM_THREADS)
            prefs.remove(Keys.ENABLE_DIARIZATION)
            prefs.remove(Keys.EXPECTED_SPEAKERS)
            prefs.remove(Keys.ENABLE_LIVE_TRANSCRIPT)
            prefs.remove(Keys.AUTO_TRANSCRIBE)
        }
    }

    suspend fun setSelectedLanguages(languages: List<String>) {
        val clean = languages.map { it.trim().lowercase() }.filter { it.isNotEmpty() && it != "auto" }.distinct()
        val encoded = if (clean.isEmpty()) "auto" else clean.joinToString(",")
        context.dataStore.edit { it[Keys.TRANSCRIPTION_LANGUAGE] = encoded }
    }

    suspend fun setEnableLiveTranscript(enabled: Boolean) {
        context.dataStore.edit { it[Keys.ENABLE_LIVE_TRANSCRIPT] = enabled }
    }

    suspend fun setEnableDiarization(enabled: Boolean) {
        context.dataStore.edit { it[Keys.ENABLE_DIARIZATION] = enabled }
    }

    suspend fun setExpectedSpeakers(count: Int) {
        context.dataStore.edit { it[Keys.EXPECTED_SPEAKERS] = count.coerceIn(0, 10) }
    }

    suspend fun setAutoTranscribe(enabled: Boolean) {
        context.dataStore.edit { it[Keys.AUTO_TRANSCRIBE] = enabled }
    }

    suspend fun setNumThreads(threads: Int) {
        context.dataStore.edit { it[Keys.NUM_THREADS] = threads.coerceIn(1, 8) }
    }

    suspend fun setEnableAdvancedStats(enabled: Boolean) {
        context.dataStore.edit { it[Keys.ENABLE_ADVANCED_STATS] = enabled }
    }
}
