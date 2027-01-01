package com.scribelocal.app.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Dao
interface MeetingDao {

    @Query("SELECT * FROM meetings ORDER BY createdAtMs DESC")
    fun observeAllMeetings(): Flow<List<MeetingEntity>>

    @Query("SELECT * FROM meetings WHERE id = :meetingId")
    fun observeMeeting(meetingId: String): Flow<MeetingEntity?>

    @Query("SELECT * FROM meetings WHERE id = :meetingId")
    suspend fun getMeeting(meetingId: String): MeetingEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertMeeting(meeting: MeetingEntity)

    @Update
    suspend fun updateMeeting(meeting: MeetingEntity)

    @Query("UPDATE meetings SET title = :title WHERE id = :meetingId")
    suspend fun renameMeeting(meetingId: String, title: String)

    @Query(
        "UPDATE meetings SET status = :status, progressPercent = :progressPercent, " +
            "progressStage = :stage, errorMessage = :error WHERE id = :meetingId"
    )
    suspend fun updateProgress(
        meetingId: String,
        status: String,
        progressPercent: Int,
        stage: String,
        error: String? = null
    )

    @Query("DELETE FROM meetings WHERE id = :meetingId")
    suspend fun deleteMeeting(meetingId: String)

    @Query("SELECT * FROM transcript_segments WHERE meetingId = :meetingId ORDER BY startMs ASC")
    fun observeSegments(meetingId: String): Flow<List<TranscriptSegmentEntity>>

    @Query("SELECT * FROM transcript_segments WHERE meetingId = :meetingId ORDER BY startMs ASC")
    suspend fun getSegments(meetingId: String): List<TranscriptSegmentEntity>

    @Query("DELETE FROM transcript_segments WHERE meetingId = :meetingId")
    suspend fun deleteSegmentsForMeeting(meetingId: String)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertSegments(segments: List<TranscriptSegmentEntity>)

    @Transaction
    suspend fun replaceTranscript(
        meetingId: String,
        segments: List<TranscriptSegmentEntity>,
        modelUsed: String,
        languageUsed: String,
        speakerCount: Int,
        snippet: String
    ) {
        deleteSegmentsForMeeting(meetingId)
        insertSegments(segments)
        val existing = getMeeting(meetingId) ?: return
        upsertMeeting(
            existing.copy(
                status = MeetingStatus.COMPLETED,
                progressPercent = 100,
                progressStage = "Done",
                errorMessage = null,
                modelUsed = modelUsed,
                languageUsed = languageUsed,
                speakerCount = speakerCount,
                summarySnippet = snippet
            )
        )
    }

    @Query("SELECT * FROM speaker_labels WHERE meetingId = :meetingId")
    fun observeSpeakerLabels(meetingId: String): Flow<List<SpeakerLabelEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertSpeakerLabel(label: SpeakerLabelEntity)
}
