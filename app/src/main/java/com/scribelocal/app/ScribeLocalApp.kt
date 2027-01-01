package com.scribelocal.app

import android.app.Application
import com.scribelocal.app.data.db.AppDatabase
import com.scribelocal.app.data.models.ModelManager
import com.scribelocal.app.data.settings.SettingsRepository

class ScribeLocalApp : Application() {
    lateinit var database: AppDatabase
        private set
    lateinit var settingsRepository: SettingsRepository
        private set
    lateinit var modelManager: ModelManager
        private set

    override fun onCreate() {
        super.onCreate()
        database = AppDatabase.getInstance(this)
        settingsRepository = SettingsRepository(this)
        modelManager = ModelManager(this)
    }
}
