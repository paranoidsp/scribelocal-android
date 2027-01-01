package com.scribelocal.app.data.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [
        MeetingEntity::class,
        TranscriptRunEntity::class,
        TranscriptSegmentEntity::class,
        SpeakerLabelEntity::class
    ],
    version = 3,
    exportSchema = false
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun meetingDao(): MeetingDao

    companion object {
        @Volatile
        private var instance: AppDatabase? = null

        internal val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE meetings ADD COLUMN activeRunId TEXT")
                db.execSQL("ALTER TABLE transcript_segments ADD COLUMN runId TEXT NOT NULL DEFAULT 'legacy'")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_transcript_segments_runId ON transcript_segments(runId)")
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS transcript_runs (
                        runId TEXT NOT NULL PRIMARY KEY,
                        meetingId TEXT NOT NULL,
                        createdAtMs INTEGER NOT NULL,
                        modelId TEXT NOT NULL,
                        modelName TEXT NOT NULL,
                        languageRequested TEXT NOT NULL,
                        isLivePass INTEGER NOT NULL,
                        vadMs INTEGER NOT NULL,
                        modelLoadMs INTEGER NOT NULL,
                        asrDecodeMs INTEGER NOT NULL,
                        diarizationMs INTEGER NOT NULL,
                        totalProcessingMs INTEGER NOT NULL,
                        audioDurationMs INTEGER NOT NULL,
                        speechDurationMs INTEGER NOT NULL,
                        silencePercent REAL NOT NULL,
                        speakerCount INTEGER NOT NULL,
                        wordCount INTEGER NOT NULL,
                        charCount INTEGER NOT NULL,
                        segmentCount INTEGER NOT NULL,
                        languagesBreakdown TEXT NOT NULL,
                        estimatedConfidencePercent INTEGER NOT NULL,
                        speakerTalkTimeSummary TEXT NOT NULL,
                        FOREIGN KEY(meetingId) REFERENCES meetings(id) ON DELETE CASCADE
                    )
                    """.trimIndent()
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS index_transcript_runs_meetingId ON transcript_runs(meetingId)")
            }
        }

        internal val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "ALTER TABLE transcript_runs ADD COLUMN expectedSpeakersRequested INTEGER NOT NULL DEFAULT 0"
                )
            }
        }

        fun getInstance(context: Context): AppDatabase {
            return instance ?: synchronized(this) {
                instance ?: Room.databaseBuilder(
                    context.applicationContext,
                    AppDatabase::class.java,
                    "scribelocal.db"
                )
                    .addMigrations(MIGRATION_1_2, MIGRATION_2_3)
                    .build()
                    .also { instance = it }
            }
        }
    }
}
