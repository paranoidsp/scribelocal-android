package com.scribelocal.app

import com.scribelocal.app.asr.DiarizationTurn
import com.scribelocal.app.asr.LocalTranscriptionEngine
import com.scribelocal.app.asr.RawSpeechChunk
import com.scribelocal.app.asr.RawTranscriptPiece
import com.scribelocal.app.asr.TranscriptStatsAnalyzer
import com.scribelocal.app.audio.WavFileHelper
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

    @Test
    fun buildTurnWindowsPreservesMultiSpeakerTurnsInsteadOfCollapsingToOneSpeaker() {
        // Real timing pattern from a 66s multi-speaker conversation where Silero VAD merged 1s-32s into one chunk
        val turns = listOf(
            DiarizationTurn(1030L, 3930L, speaker = 0),
            DiarizationTurn(5280L, 6750L, speaker = 0),
            DiarizationTurn(8540L, 10530L, speaker = 1),
            DiarizationTurn(10150L, 15470L, speaker = 0),
            DiarizationTurn(14640L, 20970L, speaker = 1),
            DiarizationTurn(20970L, 26880L, speaker = 2),
            DiarizationTurn(25650L, 34740L, speaker = 0)
        )

        val windows = LocalTranscriptionEngine.buildTurnWindows(turns, audioDurationMs = 65_920L)
        val distinctSpeakers = windows.map { it.speakerHint }.toSet()

        assertEquals(setOf(0, 1, 2), distinctSpeakers)
        assertTrue("Every turn window must stay <= 24.5s for Whisper safety", windows.all { (it.endMs - it.startMs) <= 24_500L })
    }

    @Test
    fun splitLongChunkCapsChunksAt25SecondsForWhisperSafety() {
        val thirtyOneSecSamples = FloatArray(31 * WavFileHelper.SAMPLE_RATE)
        val longChunk = RawSpeechChunk(startMs = 1530L, endMs = 32_530L, samples = thirtyOneSecSamples)

        val parts = LocalTranscriptionEngine.splitLongChunk(longChunk, maxDurationMs = 25_000L)

        assertEquals(2, parts.size)
        assertEquals(1530L, parts[0].startMs)
        assertEquals(26_530L, parts[0].endMs)
        assertEquals(26_530L, parts[1].startMs)
        assertEquals(32_530L, parts[1].endMs)
        assertTrue(parts.all { it.samples.size <= 25 * WavFileHelper.SAMPLE_RATE })
    }

    @Test
    fun selectLiveAsrModelPrefersFastPreviewModelWhenHeavyModelIsActive() {
        val installed = setOf("parakeet-tdt-0.6b-v2-int8", "moonshine-base-en-int8", "whisper-base")
        val enPick = com.scribelocal.app.service.RecordingService.selectLiveAsrModel(
            activeModelId = "parakeet-tdt-0.6b-v2-int8",
            language = "en",
            isInstalled = { it in installed }
        )
        assertEquals("moonshine-base-en-int8", enPick?.id)

        val hiPick = com.scribelocal.app.service.RecordingService.selectLiveAsrModel(
            activeModelId = "whisper-large-v3-turbo",
            language = "hi",
            isInstalled = { it in setOf("whisper-large-v3-turbo", "whisper-base") }
        )
        assertEquals("whisper-base", hiPick?.id)

        val fallbackPick = com.scribelocal.app.service.RecordingService.selectLiveAsrModel(
            activeModelId = "parakeet-tdt-0.6b-v2-int8",
            language = "en",
            isInstalled = { it == "parakeet-tdt-0.6b-v2-int8" }
        )
        assertEquals("parakeet-tdt-0.6b-v2-int8", fallbackPick?.id)
    }

    @Test
    fun constrainedLanguageResolverMapsIndicConfusionsAndFallbacks() {
        val enTe = listOf("en", "te")
        assertEquals("en", LocalTranscriptionEngine.resolveConstrainedLanguage("en", enTe))
        assertEquals("te", LocalTranscriptionEngine.resolveConstrainedLanguage("te", enTe))
        assertEquals("te", LocalTranscriptionEngine.resolveConstrainedLanguage("ml", enTe))
        assertEquals("te", LocalTranscriptionEngine.resolveConstrainedLanguage("ta", enTe))
        assertEquals("en", LocalTranscriptionEngine.resolveConstrainedLanguage("cy", enTe))

        val enHi = listOf("en", "hi")
        assertEquals("hi", LocalTranscriptionEngine.resolveConstrainedLanguage("ur", enHi))

        assertEquals(listOf("en", "te"), com.scribelocal.app.data.settings.AppSettings.parseLanguageList("en, te"))
        assertEquals("English + Telugu", com.scribelocal.app.data.settings.AppSettings.formatLanguageSummary("en,te"))
    }
}
