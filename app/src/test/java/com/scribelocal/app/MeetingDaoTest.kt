package com.scribelocal.app

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.scribelocal.app.data.db.AppDatabase
import com.scribelocal.app.data.db.MeetingDao
import com.scribelocal.app.data.db.MeetingEntity
import com.scribelocal.app.data.db.MeetingStatus
import com.scribelocal.app.data.db.SpeakerLabelEntity
import com.scribelocal.app.data.db.TranscriptRunEntity
import com.scribelocal.app.data.db.TranscriptSegmentEntity
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Real SQLite + Room DAO tests (with foreign keys enabled) to catch ON DELETE CASCADE
 * regressions, run-switching issues, and full recording->transcription persistence.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MeetingDaoTest {

    private lateinit var db: AppDatabase
    private lateinit var dao: MeetingDao

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        dao = db.meetingDao()
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun saveNewTranscriptRunPreservesRunsSegmentsAndSpeakerLabels() = runTest {
        val meetingId = "meeting-1"
        dao.upsertMeeting(
            MeetingEntity(
                id = meetingId,
                title = "Standup",
                createdAtMs = 1000L,
                durationMs = 0L,
                audioPath = "content://media/external/audio/media/42",
                status = MeetingStatus.RECORDING
            )
        )

        // Simulate RecordingService.stopRecordingAndSave updating duration/status
        val recorded = dao.getMeeting(meetingId)!!
        dao.updateMeeting(recorded.copy(durationMs = 65_920L, status = MeetingStatus.RECORDED))

        // 1. Save live transcript run
        val liveRun = TranscriptRunEntity(
            runId = "run-live",
            meetingId = meetingId,
            createdAtMs = 2000L,
            modelId = "parakeet-tdt-0.6b-v2-int8",
            modelName = "NVIDIA Parakeet TDT 0.6B v2 (Live)",
            languageRequested = "en",
            isLivePass = true,
            speakerCount = 1,
            wordCount = 6,
            segmentCount = 1
        )
        val liveSegs = listOf(
            TranscriptSegmentEntity(
                meetingId = meetingId,
                runId = "run-live",
                speakerIndex = 0,
                startMs = 1500L,
                endMs = 5000L,
                text = "Okay we will see how this goes."
            )
        )
        dao.saveNewTranscriptRun(meetingId, liveRun, liveSegs, "Okay we will see how this goes.")

        // Verify live run & segments survived saveNewTranscriptRun (regression guard for ON DELETE CASCADE)
        assertEquals(1, dao.observeRuns(meetingId).first().size)
        assertEquals(1, dao.observeAllSegments(meetingId).first().size)
        assertEquals("run-live", dao.getMeeting(meetingId)!!.activeRunId)

        // Add custom speaker label
        dao.upsertSpeakerLabel(SpeakerLabelEntity(meetingId, 0, "Alice"))

        // 2. Save post-processing polished run with 2 speakers
        val polishRun = TranscriptRunEntity(
            runId = "run-polish",
            meetingId = meetingId,
            createdAtMs = 3000L,
            modelId = "parakeet-tdt-0.6b-v2-int8",
            modelName = "NVIDIA Parakeet TDT 0.6B v2",
            languageRequested = "en",
            isLivePass = false,
            speakerCount = 2,
            wordCount = 14,
            segmentCount = 2
        )
        val polishSegs = listOf(
            TranscriptSegmentEntity(
                meetingId = meetingId,
                runId = "run-polish",
                speakerIndex = 0,
                startMs = 1500L,
                endMs = 6000L,
                text = "It is not showing any transcripts."
            ),
            TranscriptSegmentEntity(
                meetingId = meetingId,
                runId = "run-polish",
                speakerIndex = 1,
                startMs = 8500L,
                endMs = 10500L,
                text = "It will probably show it later."
            )
        )
        dao.saveNewTranscriptRun(meetingId, polishRun, polishSegs, "It is not showing any transcripts.")

        // Both runs, all 3 segments, and speaker labels MUST remain intact!
        val allRuns = dao.observeRuns(meetingId).first()
        val allSegments = dao.observeAllSegments(meetingId).first()
        val polishRunSegments = dao.observeSegmentsForRun(meetingId, "run-polish").first()
        val labels = dao.observeSpeakerLabels(meetingId).first()
        val updatedMeeting = dao.getMeeting(meetingId)!!

        assertEquals(2, allRuns.size)
        assertEquals(3, allSegments.size)
        assertEquals(2, polishRunSegments.size)
        assertEquals(1, labels.size)
        assertEquals("Alice", labels.first().displayName)
        assertEquals(MeetingStatus.COMPLETED, updatedMeeting.status)
        assertEquals("run-polish", updatedMeeting.activeRunId)
        assertEquals(2, updatedMeeting.speakerCount)
    }

    @Test
    fun upsertAndSetActiveRunDoNotCascadeDeleteChildren() = runTest {
        val meetingId = "meeting-2"
        dao.upsertMeeting(
            MeetingEntity(
                id = meetingId,
                title = "Design Review",
                createdAtMs = 1000L,
                durationMs = 30_000L,
                audioPath = "/tmp/test.wav"
            )
        )
        val run1 = TranscriptRunEntity("r1", meetingId, 1000L, "parakeet", "Parakeet", "en", speakerCount = 2)
        val run2 = TranscriptRunEntity("r2", meetingId, 2000L, "whisper-small", "Whisper Small", "en", speakerCount = 2)

        dao.saveNewTranscriptRun(
            meetingId,
            run1,
            listOf(TranscriptSegmentEntity(meetingId = meetingId, runId = "r1", speakerIndex = 0, startMs = 0, endMs = 2000, text = "Hello from Parakeet")),
            "Hello from Parakeet"
        )
        dao.saveNewTranscriptRun(
            meetingId,
            run2,
            listOf(TranscriptSegmentEntity(meetingId = meetingId, runId = "r2", speakerIndex = 0, startMs = 0, endMs = 2000, text = "Hello from Whisper")),
            "Hello from Whisper"
        )

        // Calling upsertMeeting on an existing row must NOT cascade-delete child rows
        dao.upsertMeeting(dao.getMeeting(meetingId)!!.copy(title = "Renamed Review"))
        assertEquals(2, dao.observeRuns(meetingId).first().size)
        assertEquals(2, dao.observeAllSegments(meetingId).first().size)

        // Switching active run must preserve all runs & segments
        dao.setActiveRun(meetingId, "r1")
        assertEquals("r1", dao.getMeeting(meetingId)!!.activeRunId)
        assertEquals(2, dao.observeRuns(meetingId).first().size)
        assertEquals(2, dao.observeAllSegments(meetingId).first().size)
    }

    @Test
    fun deleteRunAndFallbackUpdatesActiveRunAndClearsWhenEmpty() = runTest {
        val meetingId = "meeting-3"
        dao.upsertMeeting(
            MeetingEntity(id = meetingId, title = "Sync", createdAtMs = 1000L, durationMs = 10_000L, audioPath = "/tmp/s.wav")
        )
        val r1 = TranscriptRunEntity("r1", meetingId, 1000L, "m1", "Model 1", "en", speakerCount = 1)
        val r2 = TranscriptRunEntity("r2", meetingId, 2000L, "m2", "Model 2", "en", speakerCount = 2)

        dao.saveNewTranscriptRun(meetingId, r1, listOf(TranscriptSegmentEntity(meetingId = meetingId, runId = "r1", speakerIndex = 0, startMs = 0, endMs = 1000, text = "One")), "One")
        dao.saveNewTranscriptRun(meetingId, r2, listOf(TranscriptSegmentEntity(meetingId = meetingId, runId = "r2", speakerIndex = 0, startMs = 0, endMs = 1000, text = "Two")), "Two")
        assertEquals("r2", dao.getMeeting(meetingId)!!.activeRunId)

        // Delete active run r2 -> should fall back to r1
        dao.deleteRunAndFallback(meetingId, "r2")
        val afterFirstDelete = dao.getMeeting(meetingId)!!
        assertEquals("r1", afterFirstDelete.activeRunId)
        assertEquals("Model 1", afterFirstDelete.modelUsed)
        assertEquals(1, dao.observeAllSegments(meetingId).first().size)

        // Delete last run r1 -> activeRunId becomes null
        dao.deleteRunAndFallback(meetingId, "r1")
        val afterSecondDelete = dao.getMeeting(meetingId)!!
        assertNull(afterSecondDelete.activeRunId)
        assertTrue(dao.observeAllSegments(meetingId).first().isEmpty())
    }

    @Test
    fun deleteMeetingCascadesAllChildRows() = runTest {
        val meetingId = "meeting-4"
        dao.upsertMeeting(
            MeetingEntity(id = meetingId, title = "Delete Me", createdAtMs = 1000L, durationMs = 5_000L, audioPath = "/tmp/d.wav")
        )
        val r1 = TranscriptRunEntity("r1", meetingId, 1000L, "m1", "Model 1", "en")
        dao.saveNewTranscriptRun(
            meetingId,
            r1,
            listOf(TranscriptSegmentEntity(meetingId = meetingId, runId = "r1", speakerIndex = 0, startMs = 0, endMs = 1000, text = "Bye")),
            "Bye"
        )
        dao.upsertSpeakerLabel(SpeakerLabelEntity(meetingId, 0, "Bob"))

        dao.deleteMeeting(meetingId)

        assertNull(dao.getMeeting(meetingId))
        assertTrue(dao.observeRuns(meetingId).first().isEmpty())
        assertTrue(dao.observeAllSegments(meetingId).first().isEmpty())
        assertTrue(dao.observeSpeakerLabels(meetingId).first().isEmpty())
    }

    @Test
    fun reassignSegmentSpeakerUpdatesSegmentLabelAndRunStats() = runTest {
        val meetingId = "meeting-5"
        dao.upsertMeeting(
            MeetingEntity(id = meetingId, title = "Standup", createdAtMs = 1000L, durationMs = 20_000L, audioPath = "/tmp/st.wav")
        )
        val run = TranscriptRunEntity(
            runId = "r-standup",
            meetingId = meetingId,
            createdAtMs = 2000L,
            modelId = "whisper-medium",
            modelName = "Whisper Medium",
            languageRequested = "EN + TE",
            speakerCount = 1,
            expectedSpeakersRequested = 2
        )
        dao.saveNewTranscriptRun(
            meetingId,
            run,
            listOf(
                TranscriptSegmentEntity(meetingId = meetingId, runId = "r-standup", speakerIndex = 0, startMs = 0, endMs = 5000, text = "Hello everyone"),
                TranscriptSegmentEntity(meetingId = meetingId, runId = "r-standup", speakerIndex = 0, startMs = 5000, endMs = 9000, text = "Thanks for joining")
            ),
            "Hello everyone"
        )

        val inserted = dao.getSegmentsForRun(meetingId, "r-standup")
        assertEquals(2, inserted.size)

        // Reassign second segment to a new speaker (index 1, custom name "Priya")
        dao.reassignSegmentSpeaker(
            meetingId = meetingId,
            runId = "r-standup",
            segmentId = inserted[1].id,
            newSpeakerIndex = 1,
            newSpeakerName = "Priya"
        )

        val updatedSegs = dao.getSegmentsForRun(meetingId, "r-standup")
        assertEquals(0, updatedSegs[0].speakerIndex)
        assertEquals(1, updatedSegs[1].speakerIndex)
        assertEquals(2, dao.getRun("r-standup")!!.speakerCount)
        assertEquals(2, dao.getRun("r-standup")!!.expectedSpeakersRequested)
        assertEquals("0:5000,1:4000", dao.getRun("r-standup")!!.speakerTalkTimeSummary)
        assertEquals(2, dao.getMeeting(meetingId)!!.speakerCount)
        assertEquals("Priya", dao.observeSpeakerLabels(meetingId).first().first { it.speakerIndex == 1 }.displayName)
    }
}
