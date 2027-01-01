package com.scribelocal.app.data.db

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

object MeetingStatus {
    const val RECORDING = "RECORDING"
    const val RECORDED = "RECORDED"
    const val TRANSCRIBING = "TRANSCRIBING"
    const val COMPLETED = "COMPLETED"
    const val FAILED = "FAILED"
}

@Entity(tableName = "meetings")
data class MeetingEntity(
    @PrimaryKey val id: String,
    val title: String,
    val createdAtMs: Long,
    val durationMs: Long,
    val audioPath: String,
    val status: String = MeetingStatus.RECORDED,
    val progressPercent: Int = 0,
    val progressStage: String = "",
    val errorMessage: String? = null,
    val modelUsed: String? = null,
    val languageUsed: String? = null,
    val speakerCount: Int = 0,
    val summarySnippet: String = "",
    val activeRunId: String? = null
)

@Entity(
    tableName = "transcript_runs",
    foreignKeys = [
        ForeignKey(
            entity = MeetingEntity::class,
            parentColumns = ["id"],
            childColumns = ["meetingId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [Index("meetingId")]
)
data class TranscriptRunEntity(
    @PrimaryKey val runId: String,
    val meetingId: String,
    val createdAtMs: Long,
    val modelId: String,
    val modelName: String,
    val languageRequested: String,
    val isLivePass: Boolean = false,
    val vadMs: Long = 0L,
    val modelLoadMs: Long = 0L,
    val asrDecodeMs: Long = 0L,
    val diarizationMs: Long = 0L,
    val totalProcessingMs: Long = 0L,
    val audioDurationMs: Long = 0L,
    val speechDurationMs: Long = 0L,
    val silencePercent: Float = 0f,
    val speakerCount: Int = 0,
    val wordCount: Int = 0,
    val charCount: Int = 0,
    val segmentCount: Int = 0,
    val languagesBreakdown: String = "",
    val estimatedConfidencePercent: Int = 0,
    val speakerTalkTimeSummary: String = "", // format: "0:45200,1:18300"
    val expectedSpeakersRequested: Int = 0 // 0 = Auto, 1..6 = requested speaker count
)

@Entity(
    tableName = "transcript_segments",
    foreignKeys = [
        ForeignKey(
            entity = MeetingEntity::class,
            parentColumns = ["id"],
            childColumns = ["meetingId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [Index("meetingId"), Index("runId")]
)
data class TranscriptSegmentEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val meetingId: String,
    val runId: String = "legacy",
    val speakerIndex: Int, // -1 if diarization not run, 0..N-1 for detected speakers
    val startMs: Long,
    val endMs: Long,
    val text: String
)

@Entity(
    tableName = "speaker_labels",
    primaryKeys = ["meetingId", "speakerIndex"],
    foreignKeys = [
        ForeignKey(
            entity = MeetingEntity::class,
            parentColumns = ["id"],
            childColumns = ["meetingId"],
            onDelete = ForeignKey.CASCADE
        )
    ]
)
data class SpeakerLabelEntity(
    val meetingId: String,
    val speakerIndex: Int,
    val displayName: String
)
