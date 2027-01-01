package com.scribelocal.app.asr

import com.scribelocal.app.data.db.TranscriptSegmentEntity
import kotlin.math.roundToInt

data class ComputedTranscriptStats(
    val wordCount: Int,
    val charCount: Int,
    val segmentCount: Int,
    val speakerCount: Int,
    val speechDurationMs: Long,
    val silencePercent: Float,
    val languagesBreakdown: String,
    val estimatedConfidencePercent: Int,
    val speakerTalkTimeSummary: String
)

object TranscriptStatsAnalyzer {

    fun analyze(
        segments: List<TranscriptSegmentEntity>,
        audioDurationMs: Long,
        detectedLangTags: List<String> = emptyList(),
        diarizationConfidences: List<Float> = emptyList(),
        fallbackLanguage: String = "English"
    ): ComputedTranscriptStats {
        val fullText = segments.joinToString(" ") { it.text }.trim()
        val words = if (fullText.isEmpty()) emptyList() else fullText.split(Regex("\\s+")).filter { it.isNotBlank() }
        val wordCount = words.size
        val charCount = fullText.length
        val segmentCount = segments.size

        val talkTimeBySpeaker = mutableMapOf<Int, Long>()
        var speechDurationMs = 0L
        for (seg in segments) {
            val dur = (seg.endMs - seg.startMs).coerceAtLeast(0L)
            speechDurationMs += dur
            if (seg.speakerIndex >= 0) {
                talkTimeBySpeaker[seg.speakerIndex] = (talkTimeBySpeaker[seg.speakerIndex] ?: 0L) + dur
            }
        }

        val clampedSpeech = speechDurationMs.coerceAtMost(audioDurationMs.coerceAtLeast(speechDurationMs))
        val silencePct = if (audioDurationMs > 0L) {
            (((audioDurationMs - clampedSpeech).toFloat() / audioDurationMs.toFloat()) * 100f).coerceIn(0f, 100f)
        } else {
            0f
        }

        val uniqueSpeakers = talkTimeBySpeaker.keys.size
        val talkSummary = talkTimeBySpeaker.entries
            .sortedByDescending { it.value }
            .joinToString(",") { "${it.key}:${it.value}" }

        val langBreakdown = computeLanguageBreakdown(fullText, detectedLangTags, fallbackLanguage)
        val confidencePct = estimateConfidencePercent(
            words = words,
            segments = segments,
            diarizationConfidences = diarizationConfidences
        )

        return ComputedTranscriptStats(
            wordCount = wordCount,
            charCount = charCount,
            segmentCount = segmentCount,
            speakerCount = uniqueSpeakers,
            speechDurationMs = clampedSpeech,
            silencePercent = silencePct,
            languagesBreakdown = langBreakdown,
            estimatedConfidencePercent = confidencePct,
            speakerTalkTimeSummary = talkSummary
        )
    }

    internal fun computeLanguageBreakdown(
        text: String,
        detectedLangTags: List<String>,
        fallbackLanguage: String
    ): String {
        // 1. Character-script analysis handles code-switching (e.g. English + Telugu + Hindi/Sanskrit)
        val scriptCounts = mutableMapOf<String, Int>()
        for (ch in text) {
            if (!ch.isLetter()) continue
            val code = ch.code
            val label = when (code) {
                in 0x0041..0x024F -> "English/Latin"
                in 0x0900..0x097F -> "Devanagari (Hindi/Sanskrit)"
                in 0x0C00..0x0C7F -> "Telugu"
                in 0x0B80..0x0BFF -> "Tamil"
                in 0x0C80..0x0CFF -> "Kannada"
                in 0x0D00..0x0D7F -> "Malayalam"
                in 0x0980..0x09FF -> "Bengali"
                in 0x0A80..0x0AFF -> "Gujarati"
                in 0x0A00..0x0A7F -> "Punjabi"
                in 0x4E00..0x9FFF -> "Chinese"
                else -> "Other"
            }
            scriptCounts[label] = (scriptCounts[label] ?: 0) + 1
        }

        val totalLetters = scriptCounts.values.sum()
        if (totalLetters > 0) {
            return scriptCounts.entries
                .sortedByDescending { it.value }
                .take(4)
                .map { (lang, count) ->
                    val pct = ((count.toFloat() / totalLetters.toFloat()) * 100f).roundToInt()
                    "$lang $pct%"
                }
                .joinToString(" • ")
        }

        // 2. Fallback to model-reported language tags
        val cleanTags = detectedLangTags.map { it.trim().lowercase() }.filter { it.isNotEmpty() }
        if (cleanTags.isNotEmpty()) {
            val grouped = cleanTags.groupingBy { it }.eachCount()
            val total = cleanTags.size
            return grouped.entries
                .sortedByDescending { it.value }
                .take(4)
                .joinToString(" • ") { (code, count) ->
                    val pct = ((count.toFloat() / total.toFloat()) * 100f).roundToInt()
                    "${friendlyLangName(code)} $pct%"
                }
        }

        return friendlyLangName(fallbackLanguage)
    }

    private fun friendlyLangName(code: String): String = when (code.lowercase()) {
        "en", "english" -> "English"
        "hi", "hindi" -> "Hindi"
        "te", "telugu" -> "Telugu"
        "sa", "sanskrit" -> "Sanskrit"
        "auto" -> "Auto-detected"
        else -> code.replaceFirstChar { it.uppercase() }
    }

    /**
     * Computes a 0-100 heuristic quality score combining:
     * - Low repetition / non-hallucination ratio (Whisper hallucinations repeat identical n-grams)
     * - Reasonable speaking pace (words per second inside speech segments)
     * - Diarization clustering confidence when available
     */
    internal fun estimateConfidencePercent(
        words: List<String>,
        segments: List<TranscriptSegmentEntity>,
        diarizationConfidences: List<Float>
    ): Int {
        if (words.isEmpty() || segments.isEmpty()) return 0

        // 1. Unique bigram ratio (detects hallucination loops like "thank you thank you thank you")
        val normalized = words.map { it.lowercase().trim(',', '.', '!', '?', ';', ':') }.filter { it.isNotEmpty() }
        val nonRepetitionScore = if (normalized.size >= 4) {
            val bigrams = normalized.zipWithNext()
            val uniqueRatio = bigrams.toSet().size.toFloat() / bigrams.size.toFloat()
            (uniqueRatio * 1.15f).coerceIn(0.2f, 1.0f)
        } else {
            0.85f
        }

        // 2. Speaking rate sanity check (natural speech is ~1.0 to 4.2 words/sec)
        val totalSpeechSec = segments.sumOf { (it.endMs - it.startMs).coerceAtLeast(100L) } / 1000f
        val wps = normalized.size / totalSpeechSec.coerceAtLeast(0.5f)
        val paceScore = when {
            wps in 0.8f..4.5f -> 1.0f
            wps in 0.3f..6.0f -> 0.8f
            else -> 0.55f
        }

        // 3. Optional diarization confidence
        val validDiar = diarizationConfidences.filter { it > 0f && it <= 1f }
        val baseScore = (0.65f * nonRepetitionScore + 0.35f * paceScore)
        val combined = if (validDiar.isNotEmpty()) {
            val avgDiar = validDiar.average().toFloat()
            (0.75f * baseScore + 0.25f * avgDiar)
        } else {
            baseScore
        }

        return (combined * 100f).roundToInt().coerceIn(10, 99)
    }
}
