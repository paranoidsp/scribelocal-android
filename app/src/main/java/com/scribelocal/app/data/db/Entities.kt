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
    val summarySnippet: String = ""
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
    indices = [Index("meetingId")]
)
data class TranscriptSegmentEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val meetingId: String,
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
