package com.scribelocal.app

import com.scribelocal.app.asr.DiarizationTurn
import com.scribelocal.app.asr.LocalTranscriptionEngine
import com.scribelocal.app.asr.RawTranscriptPiece
import com.scribelocal.app.asr.TranscriptStatsAnalyzer
import com.scribelocal.app.data.db.TranscriptSegmentEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TranscriptPipelineTest {

    @Test
    fun alignAndMergeSeparatesSpeakersAndMergesShortSameSpeakerGaps() {
        val pieces = listOf(
            RawTranscriptPiece(1600L, 3400L, "A pencil with black lead writes best."),
            RawTranscriptPiece(4400L, 6500L, "The lamp shone with a steady green flame."),
            RawTranscriptPiece(9300L, 11500L, "Clothes and lodging are free to new men."),
            RawTranscriptPiece(12200L, 14700L, "The glow deepened in the eyes of the sweet girl.")
        )
        val turns = listOf(
            DiarizationTurn(1620L, 3270L, speaker = 0, confidence = 0.92f),
            DiarizationTurn(4440L, 6430L, speaker = 0, confidence = 0.90f),
            DiarizationTurn(9350L, 11460L, speaker = 1, confidence = 0.88f),
            DiarizationTurn(12180L, 14640L, speaker = 1, confidence = 0.91f)
        )

        val aligned = LocalTranscriptionEngine.alignAndMerge("m1", "run1", pieces, turns)

        // Gap between turn 0 (3400) and 1 (4400) is 1000ms <= 1800ms -> merged into Speaker 0
        // Gap between turn 2 (11500) and 3 (12200) is 700ms <= 1800ms -> merged into Speaker 1
        assertEquals(2, aligned.size)
        assertEquals(0, aligned[0].speakerIndex)
        assertEquals(1, aligned[1].speakerIndex)
        assertEquals("run1", aligned[0].runId)
        assertTrue(aligned[0].text.contains("pencil") && aligned[0].text.contains("lamp"))
        assertTrue(aligned[1].text.contains("Clothes") && aligned[1].text.contains("glow"))
    }

    @Test
    fun statsAnalyzerComputesSilenceLanguagesAndConfidence() {
        val segments = listOf(
            TranscriptSegmentEntity(
                meetingId = "m1",
                runId = "r1",
                speakerIndex = 0,
                startMs = 0L,
                endMs = 4000L,
                text = "Hello everyone welcome to the meeting"
            ),
            TranscriptSegmentEntity(
                meetingId = "m1",
                runId = "r1",
                speakerIndex = 1,
                startMs = 6000L,
                endMs = 10000L,
                text = "నమస్కారం అందరికీ धन्यवाद"
            )
        )

        val stats = TranscriptStatsAnalyzer.analyze(
            segments = segments,
            audioDurationMs = 16000L,
            diarizationConfidences = listOf(0.90f, 0.88f)
        )

        assertEquals(2, stats.speakerCount)
        assertEquals(8000L, stats.speechDurationMs)
        assertEquals(50.0f, stats.silencePercent, 0.1f)
        assertEquals(9, stats.wordCount)
        assertTrue(stats.languagesBreakdown.contains("English/Latin"))
        assertTrue(stats.languagesBreakdown.contains("Telugu"))
        assertTrue(stats.languagesBreakdown.contains("Devanagari"))
        assertTrue(stats.estimatedConfidencePercent in 70..99)
    }

    @Test
    fun statsAnalyzerPenalizesRepetitiveHallucinations() {
        val hallucinated = listOf(
            TranscriptSegmentEntity(
                meetingId = "m1",
                runId = "r1",
                speakerIndex = 0,
                startMs = 0L,
                endMs = 10000L,
                text = "thank you thank you thank you thank you thank you thank you thank you thank you"
            )
        )
        val clean = listOf(
            TranscriptSegmentEntity(
                meetingId = "m1",
                runId = "r1",
                speakerIndex = 0,
                startMs = 0L,
                endMs = 10000L,
                text = "We reviewed the quarterly roadmap and agreed to ship the offline meeting transcriber this Friday."
            )
        )

        val badScore = TranscriptStatsAnalyzer.analyze(hallucinated, 10000L).estimatedConfidencePercent
        val goodScore = TranscriptStatsAnalyzer.analyze(clean, 10000L).estimatedConfidencePercent
        assertTrue("Expected clean ($goodScore) > hallucinated ($badScore)", goodScore > badScore + 20)
    }
}
