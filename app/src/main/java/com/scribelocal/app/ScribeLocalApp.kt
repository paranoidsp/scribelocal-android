package com.scribelocal.app

import android.app.Application
import com.scribelocal.app.data.db.AppDatabase
import com.scribelocal.app.data.models.ModelManager
import com.scribelocal.app.data.settings.SettingsRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class ScribeLocalApp : Application() {
    lateinit var database: AppDatabase
        private set
    lateinit var settingsRepository: SettingsRepository
        private set
    lateinit var modelManager: ModelManager
        private set

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onCreate() {
        super.onCreate()
        database = AppDatabase.getInstance(this)
        settingsRepository = SettingsRepository(this)
        modelManager = ModelManager(this)

        // Quietly download recommended default models in the background on startup (RAM & language aware)
        appScope.launch {
            val settings = settingsRepository.getSettings()
            modelManager.ensureRecommendedModelsForLanguage(
                languageCode = settings.transcriptionLanguage,
                tier = settings.effectiveMemoryTier
            )
        }
    }
}
