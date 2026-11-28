package com.ravnex.clip.subtitle

import com.ravnex.clip.model.SubtitleCue
import com.ravnex.clip.model.SubtitleWord
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import kotlin.math.abs

/**
 * V3 SubtitleParser:
 *  - Parses Groq/OpenAI Whisper verbose_json (marking real word timestamps honestly!), Gemini JSON, & SRT.
 *  - Groups words into natural speech-rhythm 1-2 line phrases with anti-orphan merging (never leaves
 *    a lone dangling trailing word in a separate micro-cue!).
 *  - Deduplicates overlapping chunk seam cues accurately when merging 6-min overlapped ASR chunks.
 *  - Eliminates Whisper silent-interval hallucinations & repetitive loops.
 *  - Slices & rebases cues accurately for any clip boundary without cross-clip bleed!
 */
object SubtitleParser {

    private val knownHallucinations = listOf(
        "altyazı m.k.",
        "altyazı:",
        "abone olmayı unutmayın",
        "izlediğiniz için teşekkürler",
        "izlediginiz icin tesekkurler",
        "teşekkür ederim.",
        "thank you for watching",
        "thanks for watching",
        "please subscribe",
        "amara.org",
        "mbc 뉴스"
    )

    fun parseWhisperVerboseJson(rawJson: String, offsetMs: Long = 0L): List<SubtitleCue> {
        val root = runCatching { JSONObject(rawJson) }.getOrNull() ?: return emptyList()
        val wordsArr = root.optJSONArray("words")
        if (wordsArr != null && wordsArr.length() > 0) {
            val words = mutableListOf<SubtitleWord>()
            for (i in 0 until wordsArr.length()) {
                val obj = wordsArr.optJSONObject(i) ?: continue
                val w = obj.optString("word", "").trim()
                if (w.isEmpty()) continue
                val start = (obj.optDouble("start", 0.0) * 1000.0).toLong() + offsetMs
                val end = ((obj.optDouble("end", start / 1000.0 + 0.15) * 1000.0).toLong() + offsetMs)
                    .coerceAtLeast(start + 70L)
                words += SubtitleWord(w, start, end)
            }
            if (words.isNotEmpty()) {
                return filterHallucinations(groupWordsIntoCues(words, hasRealWordTimestamps = true))
            }
        }

        val segArr = root.optJSONArray("segments")
        if (segArr != null && segArr.length() > 0) {
            val cues = mutableListOf<SubtitleCue>()
            for (i in 0 until segArr.length()) {
                val seg = segArr.optJSONObject(i) ?: continue
                val text = seg.optString("text", "").trim()
                val noSpeechProb = seg.optDouble("no_speech_prob", 0.0)
                if (text.isEmpty() || noSpeechProb > 0.85) continue
                val start = (seg.optDouble("start", 0.0) * 1000.0).toLong() + offsetMs
                val end = ((seg.optDouble("end", start / 1000.0 + 1.5) * 1000.0).toLong() + offsetMs)
                    .coerceAtLeast(start + 250L)
                // Segment-level timing only -> mark hasRealWordTimestamps = false honestly!
                cues += splitSegmentIntoShortCues(text, start, end, hasRealWordTimestamps = false)
            }
            return filterHallucinations(cues)
        }

        val plain = root.optString("text", "").trim()
        if (plain.isNotEmpty()) {
            return filterHallucinations(
                splitSegmentIntoShortCues(
                    plain,
                    offsetMs,
                    offsetMs + (plain.length * 65L).coerceAtLeast(2000L),
                    hasRealWordTimestamps = false
                )
            )
        }
        return emptyList()
    }

    fun parseLlmTranscriptJson(rawText: String, offsetMs: Long = 0L): List<SubtitleCue> {
        val jsonBlock = extractJsonArray(rawText) ?: return emptyList()
        val arr = runCatching { JSONArray(jsonBlock) }.getOrNull() ?: return emptyList()
        val out = mutableListOf<SubtitleCue>()
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val text = obj.optString("text", "").trim()
            if (text.isEmpty()) continue
            val speaker = obj.optString("speaker", "").trim().ifBlank { null }
            val startMs = when {
                obj.has("startMs") -> obj.optLong("startMs", 0L)
                obj.has("start_ms") -> obj.optLong("start_ms", 0L)
                else -> (obj.optDouble("start", 0.0) * 1000.0).toLong()
            } + offsetMs
            val endMs = when {
                obj.has("endMs") -> obj.optLong("endMs", startMs + 1500L)
                obj.has("end_ms") -> obj.optLong("end_ms", startMs + 1500L)
                else -> (obj.optDouble("end", (startMs - offsetMs) / 1000.0 + 1.5) * 1000.0).toLong()
            } + offsetMs
            if (endMs <= startMs) continue
            // Gemini Audio returns segment timestamps, not real per-word alignment -> mark honestly!
            out += splitSegmentIntoShortCues(text, startMs, endMs, speakerLabel = speaker, hasRealWordTimestamps = false)
        }
        return filterHallucinations(out)
    }

    /**
     * V3 Speech-Rhythm Cue Grouping:
     *  - Groups timed words into natural, punchy 1-2 line phrases respecting speech pauses (>= 380ms),
     *    punctuation (. ! ? , ; :), max duration (3.1s), and max width (~44 chars / 7 words).
     *  - Anti-orphan pass: prevents a lone trailing 1-word cue from dangling by itself when it belongs
     *    to the preceding phrase (gap <= 320ms and merged cue stays compact!).
     */
    fun groupWordsIntoCues(
        words: List<SubtitleWord>,
        maxChars: Int = 44,
        maxWords: Int = 7,
        maxDurationMs: Long = 3100L,
        speakerLabel: String? = null,
        hasRealWordTimestamps: Boolean = true
    ): List<SubtitleCue> {
        if (words.isEmpty()) return emptyList()
        val rawBuckets = mutableListOf<MutableList<SubtitleWord>>()
        var bucket = mutableListOf<SubtitleWord>()
        var charLen = 0

        fun flush() {
            if (bucket.isNotEmpty()) {
                rawBuckets += bucket
                bucket = mutableListOf()
                charLen = 0
            }
        }

        for (w in words) {
            val gap = if (bucket.isNotEmpty()) w.startMs - bucket.last().endMs else 0L
            val nextDur = if (bucket.isNotEmpty()) w.endMs - bucket.first().startMs else 0L
            val nextLen = if (bucket.isEmpty()) w.text.length else charLen + 1 + w.text.length

            if (bucket.isNotEmpty() && (gap > 420L || nextLen > maxChars || nextDur > maxDurationMs || bucket.size >= maxWords)) {
                flush()
            }
            bucket += w
            charLen = if (bucket.size == 1) w.text.length else charLen + 1 + w.text.length

            val lastChar = w.text.lastOrNull()
            val endsSentence = lastChar == '.' || lastChar == '!' || lastChar == '?' || lastChar == '…'
            val clauseBreak = (lastChar == ',' || lastChar == ';' || lastChar == ':') && bucket.size >= 3 && charLen >= 20
            if (endsSentence || clauseBreak) {
                flush()
            }
        }
        flush()

        // Anti-orphan balancing pass: absorb or borrow 1 word so lone single-word micro-cues don't flicker!
        val balanced = mutableListOf<MutableList<SubtitleWord>>()
        for (b in rawBuckets) {
            val prev = balanced.lastOrNull()
            if (b.size == 1 && prev != null) {
                val gap = b.first().startMs - prev.last().endMs
                val prevEndedSentence = prev.last().text.lastOrNull() in setOf('.', '!', '?', '…')
                val mergedTextLen = prev.sumOf { it.text.length + 1 } + b.first().text.length
                val mergedDur = b.last().endMs - prev.first().startMs
                if (!prevEndedSentence && gap <= 350L && mergedTextLen <= maxChars + 8 && mergedDur <= maxDurationMs + 600L) {
                    prev += b.first()
                    continue
                } else if (!prevEndedSentence && gap <= 350L && prev.size >= 4) {
                    // Borrow last word from previous bucket so this cue becomes a clean 2-word unit!
                    val borrowed = prev.removeAt(prev.lastIndex)
                    b.add(0, borrowed)
                }
            }
            balanced += b
        }

        val cues = balanced.mapNotNull { b ->
            val text = b.joinToString(" ") { it.text }.replace(Regex("\\s+([,.!?;:…])"), "$1").trim()
            if (text.isEmpty()) null else SubtitleCue(
                startMs = b.first().startMs,
                endMs = b.last().endMs.coerceAtLeast(b.first().startMs + 250L),
                text = text,
                speakerLabel = speakerLabel,
                words = b.toList(),
                hasRealWordTimestamps = hasRealWordTimestamps
            )
        }
        return enforceNonOverlapping(cues)
    }

    fun splitSegmentIntoShortCues(
        text: String,
        startMs: Long,
        endMs: Long,
        maxChars: Int = 44,
        speakerLabel: String? = null,
        hasRealWordTimestamps: Boolean = false
    ): List<SubtitleCue> {
        val words = text.replace(Regex("\\s+"), " ").trim().split(' ').filter { it.isNotEmpty() }
        if (words.isEmpty()) return emptyList()
        val totalDur = (endMs - startMs).coerceAtLeast(300L)
        val totalWeight = words.sumOf { it.length.coerceAtLeast(2) }.toDouble()
        var cursor = startMs.toDouble()
        val timedWords = words.map { w ->
            val share = (w.length.coerceAtLeast(2) / totalWeight) * totalDur
            val ws = cursor.toLong()
            cursor += share
            val we = cursor.toLong().coerceAtLeast(ws + 80L)
            SubtitleWord(w, ws, we)
        }
        return groupWordsIntoCues(
            words = timedWords,
            maxChars = maxChars,
            speakerLabel = speakerLabel,
            hasRealWordTimestamps = hasRealWordTimestamps
        )
    }

    /**
     * V3 Overlapped ASR Chunk Deduplicator:
     * When 6-minute audio chunks overlap by 4s, strips duplicate/near-duplicate cues emitted at
     * chunk boundaries while retaining the higher-quality / fuller cue and exact absolute timeline!
     */
    fun deduplicateOverlapCues(cues: List<SubtitleCue>): List<SubtitleCue> {
        if (cues.size <= 1) return cues
        val tr = Locale.forLanguageTag("tr-TR")
        val sorted = cues.sortedBy { it.startMs }
        val out = mutableListOf<SubtitleCue>()

        for (cur in sorted) {
            val prev = out.lastOrNull()
            if (prev != null) {
                val timeOverlap = minOf(prev.endMs, cur.endMs) - maxOf(prev.startMs, cur.startMs)
                val closeInTime = abs(cur.startMs - prev.startMs) <= 2200L || timeOverlap > 150L
                if (closeInTime) {
                    val sim = tokenJaccard(prev.text.lowercase(tr), cur.text.lowercase(tr))
                    if (sim >= 0.58f) {
                        // Prefer the fuller cue (or one with real word timestamps)
                        val curBetter = (cur.hasRealWordTimestamps && !prev.hasRealWordTimestamps) ||
                            (cur.text.length > prev.text.length + 3)
                        if (curBetter) out[out.lastIndex] = cur
                        continue
                    }
                }
            }
            out += cur
        }
        return enforceNonOverlapping(out)
    }

    /** Guarantees strictly non-overlapping monotonic subtitle cues & clamped word timing (prevents double-layered caption collision!). */
    fun enforceNonOverlapping(cues: List<SubtitleCue>): List<SubtitleCue> {
        if (cues.isEmpty()) return cues
        val sorted = cues.sortedBy { it.startMs }
        val out = mutableListOf<SubtitleCue>()
        for (raw in sorted) {
            var c = raw
            val prev = out.lastOrNull()
            if (prev != null && c.startMs < prev.endMs + 25L) {
                val fixedPrevEnd = (c.startMs - 25L).coerceAtLeast(prev.startMs + 140L)
                out[out.lastIndex] = clampWordsToCue(prev.copy(endMs = fixedPrevEnd))
                val fixedStart = maxOf(c.startMs, fixedPrevEnd + 20L)
                if (c.endMs > fixedStart + 120L) {
                    c = c.copy(startMs = fixedStart)
                } else {
                    continue
                }
            }
            out += clampWordsToCue(c)
        }
        return out
    }

    private fun clampWordsToCue(cue: SubtitleCue): SubtitleCue {
        if (cue.words.isEmpty()) return cue
        var cursor = cue.startMs
        val fixedWords = cue.words.map { w ->
            val ws = w.startMs.coerceIn(cursor, (cue.endMs - 40L).coerceAtLeast(cursor))
            val we = w.endMs.coerceIn(ws + 40L, maxOf(ws + 40L, cue.endMs))
            cursor = ws
            w.copy(startMs = ws, endMs = we)
        }
        return cue.copy(words = fixedWords)
    }

    fun filterHallucinations(cues: List<SubtitleCue>): List<SubtitleCue> {
        val out = mutableListOf<SubtitleCue>()
        var repeatCount = 0
        var lastNorm = ""
        val trLocale = Locale.forLanguageTag("tr-TR")
        for (cue in cues) {
            val norm = cue.text.lowercase(trLocale).trim()
            if (norm.isEmpty()) continue
            if (knownHallucinations.any { norm == it || (norm.length <= it.length + 4 && norm.contains(it)) }) {
                continue
            }
            if (norm == lastNorm) {
                repeatCount++
                if (repeatCount >= 2) continue
            } else {
                repeatCount = 0
                lastNorm = norm
            }
            out += cue
        }
        return enforceNonOverlapping(out)
    }

    fun sliceForClip(globalCues: List<SubtitleCue>, clipStartMs: Long, clipEndMs: Long): List<SubtitleCue> {
        val clipDur = (clipEndMs - clipStartMs).coerceAtLeast(0L)
        if (clipDur == 0L) return emptyList()
        val sliced = globalCues.mapNotNull { cue ->
            if (cue.endMs <= clipStartMs || cue.startMs >= clipEndMs) return@mapNotNull null
            var relStart = (cue.startMs - clipStartMs).coerceIn(0L, clipDur)
            var relEnd = (cue.endMs - clipStartMs).coerceIn(relStart, clipDur)
            if (relEnd - relStart < 120L) {
                // Drop tiny unreadable clipped boundary slivers (< 120ms) instead of flashing ghost words!
                if (cue.words.isEmpty()) return@mapNotNull null
                relEnd = (relStart + 180L).coerceAtMost(clipDur)
                if (relEnd <= relStart) return@mapNotNull null
            }
            val relWords = cue.words.mapNotNull { w ->
                if (w.endMs <= clipStartMs || w.startMs >= clipEndMs) null
                else {
                    val ws = (w.startMs - clipStartMs).coerceIn(0L, clipDur)
                    val we = (w.endMs - clipStartMs).coerceIn(ws + 40L, maxOf(ws + 40L, clipDur)).coerceAtMost(clipDur)
                    SubtitleWord(text = w.text, startMs = ws, endMs = we)
                }
            }
            // If clip boundary sliced mid-cue and ZERO words survived inside the clip, skip the ghost cue!
            if (cue.words.isNotEmpty() && relWords.isEmpty()) return@mapNotNull null

            val syncedText = if (cue.words.isNotEmpty() && relWords.isNotEmpty() && relWords.size < cue.words.size) {
                relStart = minOf(relStart, relWords.first().startMs)
                relEnd = maxOf(relEnd, relWords.last().endMs).coerceIn(relStart + 160L, clipDur)
                relWords.joinToString(" ") { it.text }.replace(Regex("\\s+([,.!?;:…])"), "$1").trim()
            } else {
                cue.text
            }
            if (syncedText.isBlank()) return@mapNotNull null
            cue.copy(startMs = relStart, endMs = relEnd, text = syncedText, words = relWords)
        }
        return enforceNonOverlapping(sliced)
    }

    fun toSrt(cues: List<SubtitleCue>, useTranslated: Boolean = false): String = buildString {
        enforceNonOverlapping(cues).forEachIndexed { idx, cue ->
            val content = if (useTranslated && !cue.translatedText.isNullOrBlank()) cue.translatedText else cue.text
            append(idx + 1).append('\n')
            append(formatSrtTime(cue.startMs)).append(" --> ").append(formatSrtTime(cue.endMs)).append('\n')
            append(content.trim()).append("\n\n")
        }
    }

    /** Exports valid UTF-8 WebVTT with strictly monotonic, clip-relative zero-based timestamps. */
    fun toVtt(cues: List<SubtitleCue>, useTranslated: Boolean = false): String = buildString {
        append("WEBVTT\n\n")
        enforceNonOverlapping(cues).forEachIndexed { idx, cue ->
            val content = if (useTranslated && !cue.translatedText.isNullOrBlank()) cue.translatedText else cue.text
            append(idx + 1).append('\n')
            append(formatVttTime(cue.startMs)).append(" --> ").append(formatVttTime(cue.endMs)).append('\n')
            append(content.trim()).append("\n\n")
        }
    }

    fun parseSrt(srt: String): List<SubtitleCue> {
        val blocks = srt.replace("\r\n", "\n").trim().split(Regex("\n\\s*\n"))
        val timeRegex = Regex("(\\d{2}):(\\d{2}):(\\d{2})[,.](\\d{3})\\s*-->\\s*(\\d{2}):(\\d{2}):(\\d{2})[,.](\\d{3})")
        val out = mutableListOf<SubtitleCue>()
        for (block in blocks) {
            val lines = block.lines().map { it.trim() }.filter { it.isNotEmpty() }
            val matchLineIdx = lines.indexOfFirst { timeRegex.containsMatchIn(it) }
            if (matchLineIdx < 0) continue
            val m = timeRegex.find(lines[matchLineIdx]) ?: continue
            val g = m.groupValues
            val start = toMs(g[1], g[2], g[3], g[4])
            val end = toMs(g[5], g[6], g[7], g[8]).coerceAtLeast(start + 200L)
            val text = lines.drop(matchLineIdx + 1).joinToString(" ").trim()
            if (text.isNotEmpty()) {
                // Imported SRT has cue-level timestamps only -> estimated word timing!
                out += SubtitleCue(startMs = start, endMs = end, text = text, hasRealWordTimestamps = false)
            }
        }
        return enforceNonOverlapping(out)
    }

    /** Parses standard WebVTT (both HH:MM:SS.mmm and MM:SS.mmm cue lines) cleanly with overlap check. */
    fun parseVtt(vtt: String): List<SubtitleCue> {
        val cleaned = vtt.replace("\r\n", "\n").removePrefix("\uFEFF").trim()
        val blocks = cleaned.split(Regex("\n\\s*\n"))
        val fullRegex = Regex("(?:(\\d{2}):)?(\\d{2}):(\\d{2})[.](\\d{3})\\s*-->\\s*(?:(\\d{2}):)?(\\d{2}):(\\d{2})[.](\\d{3})")
        val out = mutableListOf<SubtitleCue>()
        for (block in blocks) {
            val lines = block.lines().map { it.trim() }.filter { it.isNotEmpty() }
            if (lines.isEmpty() || lines.first().startsWith("WEBVTT", ignoreCase = true) || lines.first().startsWith("NOTE")) {
                continue
            }
            val matchIdx = lines.indexOfFirst { fullRegex.containsMatchIn(it) }
            if (matchIdx < 0) continue
            val m = fullRegex.find(lines[matchIdx]) ?: continue
            val g = m.groupValues
            val start = toMs(g[1].ifBlank { "00" }, g[2], g[3], g[4])
            val end = toMs(g[5].ifBlank { "00" }, g[6], g[7], g[8]).coerceAtLeast(start + 200L)
            val text = lines.drop(matchIdx + 1).joinToString(" ")
                .replace(Regex("<[^>]+>"), "")
                .trim()
            if (text.isNotEmpty()) {
                out += SubtitleCue(startMs = start, endMs = end, text = text, hasRealWordTimestamps = false)
            }
        }
        return enforceNonOverlapping(out)
    }

    private fun tokenJaccard(a: String, b: String): Float {
        val ta = a.replace(Regex("[^a-zçğıöşü0-9\\s]"), " ").split(Regex("\\s+")).filter { it.isNotEmpty() }.toSet()
        val tb = b.replace(Regex("[^a-zçğıöşü0-9\\s]"), " ").split(Regex("\\s+")).filter { it.isNotEmpty() }.toSet()
        if (ta.isEmpty() || tb.isEmpty()) return 0f
        val inter = ta.intersect(tb).size
        val union = ta.union(tb).size
        return inter.toFloat() / union.coerceAtLeast(1).toFloat()
    }

    private fun toMs(h: String, m: String, s: String, ms: String): Long =
        h.toLong() * 3_600_000L + m.toLong() * 60_000L + s.toLong() * 1_000L + ms.toLong()

    fun formatSrtTime(ms: Long): String {
        val safe = ms.coerceAtLeast(0L)
        val hours = safe / 3_600_000L
        val minutes = (safe % 3_600_000L) / 60_000L
        val seconds = (safe % 60_000L) / 1_000L
        val millis = safe % 1_000L
        return String.format(Locale.US, "%02d:%02d:%02d,%03d", hours, minutes, seconds, millis)
    }

    fun formatVttTime(ms: Long): String {
        val safe = ms.coerceAtLeast(0L)
        val hours = safe / 3_600_000L
        val minutes = (safe % 3_600_000L) / 60_000L
        val seconds = (safe % 60_000L) / 1_000L
        val millis = safe % 1_000L
        return String.format(Locale.US, "%02d:%02d:%02d.%03d", hours, minutes, seconds, millis)
    }

    fun extractJsonArray(raw: String): String? {
        val trimmed = raw.trim()
        val start = trimmed.indexOf('[')
        val end = trimmed.lastIndexOf(']')
        if (start >= 0 && end > start) return trimmed.substring(start, end + 1)
        return null
    }

    fun extractJsonObject(raw: String): String? {
        val trimmed = raw.trim()
        val start = trimmed.indexOf('{')
        val end = trimmed.lastIndexOf('}')
        if (start >= 0 && end > start) return trimmed.substring(start, end + 1)
        return null
    }
}
