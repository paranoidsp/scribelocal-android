package com.scribelocal.app.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Update
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

@Dao
interface MeetingDao {

    @Query("SELECT * FROM meetings ORDER BY createdAtMs DESC")
    fun observeAllMeetings(): Flow<List<MeetingEntity>>

    @Query("SELECT * FROM meetings WHERE id = :meetingId")
    fun observeMeeting(meetingId: String): Flow<MeetingEntity?>

    @Query("SELECT * FROM meetings WHERE id = :meetingId")
    suspend fun getMeeting(meetingId: String): MeetingEntity?

    @Upsert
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

    // --- Runs (multi-model transcript versions) ---

    @Query("SELECT * FROM transcript_runs WHERE meetingId = :meetingId ORDER BY createdAtMs DESC")
    fun observeRuns(meetingId: String): Flow<List<TranscriptRunEntity>>

    @Query("SELECT * FROM transcript_runs WHERE meetingId = :meetingId ORDER BY createdAtMs DESC")
    suspend fun getRuns(meetingId: String): List<TranscriptRunEntity>

    @Query("SELECT * FROM transcript_runs WHERE runId = :runId")
    suspend fun getRun(runId: String): TranscriptRunEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertRun(run: TranscriptRunEntity)

    @Query("DELETE FROM transcript_runs WHERE runId = :runId")
    suspend fun deleteRun(runId: String)

    @Query("DELETE FROM transcript_segments WHERE runId = :runId")
    suspend fun deleteSegmentsForRun(runId: String)

    @Query("SELECT * FROM transcript_segments WHERE meetingId = :meetingId AND runId = :runId ORDER BY startMs ASC")
    fun observeSegmentsForRun(meetingId: String, runId: String): Flow<List<TranscriptSegmentEntity>>

    @Query("SELECT * FROM transcript_segments WHERE meetingId = :meetingId ORDER BY startMs ASC")
    fun observeAllSegments(meetingId: String): Flow<List<TranscriptSegmentEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertSegments(segments: List<TranscriptSegmentEntity>)

    @Transaction
    suspend fun saveNewTranscriptRun(
        meetingId: String,
        run: TranscriptRunEntity,
        segments: List<TranscriptSegmentEntity>,
        snippet: String
    ) {
        insertRun(run)
        insertSegments(segments)
        val existing = getMeeting(meetingId) ?: return
        updateMeeting(
            existing.copy(
                status = MeetingStatus.COMPLETED,
                progressPercent = 100,
                progressStage = "Done",
                errorMessage = null,
                modelUsed = run.modelName,
                languageUsed = run.languageRequested,
                speakerCount = run.speakerCount,
                summarySnippet = snippet,
                activeRunId = run.runId
            )
        )
    }

    @Transaction
    suspend fun setActiveRun(meetingId: String, runId: String) {
        val run = getRun(runId) ?: return
        val existing = getMeeting(meetingId) ?: return
        updateMeeting(
            existing.copy(
                activeRunId = run.runId,
                modelUsed = run.modelName,
                languageUsed = run.languageRequested,
                speakerCount = run.speakerCount
            )
        )
    }

    @Transaction
    suspend fun deleteRunAndFallback(meetingId: String, runId: String) {
        deleteSegmentsForRun(runId)
        deleteRun(runId)
        val existing = getMeeting(meetingId) ?: return
        if (existing.activeRunId == runId || existing.activeRunId == null) {
            val fallback = getRuns(meetingId).firstOrNull()
            if (fallback != null) {
                updateMeeting(
                    existing.copy(
                        activeRunId = fallback.runId,
                        modelUsed = fallback.modelName,
                        languageUsed = fallback.languageRequested,
                        speakerCount = fallback.speakerCount
                    )
                )
            } else {
                updateMeeting(
                    existing.copy(
                        activeRunId = null,
                        modelUsed = null,
                        languageUsed = null,
                        speakerCount = 0,
                        summarySnippet = ""
                    )
                )
            }
        }
    }

    @Query("SELECT * FROM transcript_segments WHERE meetingId = :meetingId AND runId = :runId ORDER BY startMs ASC")
    suspend fun getSegmentsForRun(meetingId: String, runId: String): List<TranscriptSegmentEntity>

    @Query("UPDATE transcript_segments SET speakerIndex = :speakerIndex WHERE id = :segmentId")
    suspend fun updateSegmentSpeaker(segmentId: Long, speakerIndex: Int)

    @Query("UPDATE transcript_runs SET speakerCount = :speakerCount, speakerTalkTimeSummary = :talkTimeSummary WHERE runId = :runId")
    suspend fun updateRunSpeakerStats(runId: String, speakerCount: Int, talkTimeSummary: String)

    @Query("UPDATE meetings SET speakerCount = :speakerCount WHERE id = :meetingId")
    suspend fun updateMeetingSpeakerCount(meetingId: String, speakerCount: Int)

    @Transaction
    suspend fun reassignSegmentSpeaker(
        meetingId: String,
        runId: String,
        segmentId: Long,
        newSpeakerIndex: Int,
        newSpeakerName: String? = null
    ) {
        updateSegmentSpeaker(segmentId, newSpeakerIndex)
        if (!newSpeakerName.isNullOrBlank() && newSpeakerIndex >= 0) {
            upsertSpeakerLabel(SpeakerLabelEntity(meetingId, newSpeakerIndex, newSpeakerName.trim()))
        }
        val runSegments = getSegmentsForRun(meetingId, runId)
        val speakerDurations = linkedMapOf<Int, Long>()
        for (seg in runSegments) {
            if (seg.speakerIndex >= 0) {
                val dur = (seg.endMs - seg.startMs).coerceAtLeast(0L)
                speakerDurations[seg.speakerIndex] = (speakerDurations[seg.speakerIndex] ?: 0L) + dur
            }
        }
        val distinctCount = speakerDurations.size
        val summary = speakerDurations.entries
            .sortedByDescending { it.value }
            .joinToString(",") { "${it.key}:${it.value}" }
        updateRunSpeakerStats(runId, distinctCount, summary)
        val meeting = getMeeting(meetingId)
        if (meeting != null && (meeting.activeRunId == runId || meeting.activeRunId == null)) {
            updateMeetingSpeakerCount(meetingId, distinctCount)
        }
    }

    @Query("SELECT * FROM speaker_labels WHERE meetingId = :meetingId")
    fun observeSpeakerLabels(meetingId: String): Flow<List<SpeakerLabelEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertSpeakerLabel(label: SpeakerLabelEntity)
}
