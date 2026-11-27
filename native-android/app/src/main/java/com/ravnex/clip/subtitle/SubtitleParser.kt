package com.ravnex.clip.subtitle

import com.ravnex.clip.model.SubtitleCue
import com.ravnex.clip.model.SubtitleWord
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

/**
 * Parses Whisper verbose_json (Groq / OpenAI), Gemini JSON transcripts, and SRT files.
 * Includes anti-hallucination filtering (prevents Whisper silent-segment junk loops) and
 * clean clip time-slicing so trimmed clips keep exact subtitle sync.
 */
object SubtitleParser {

    private val knownHallucinations = listOf(
        "altyazı m.k.",
        "altyazı:",
        "abone olmayı unutmayın",
        "izlediğiniz için teşekkürler",
        "teşekkür ederim.",
        "thank you for watching",
        "thanks for watching",
        "please subscribe",
        "amara.org",
        "mbc 뉴스"
    )

    /** Parses Groq/OpenAI Whisper verbose_json (preferring word-level timing if present). */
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
                    .coerceAtLeast(start + 80L)
                words += SubtitleWord(w, start, end)
            }
            if (words.isNotEmpty()) {
                return filterHallucinations(groupWordsIntoCues(words))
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
                cues += splitSegmentIntoShortCues(text, start, end)
            }
            return filterHallucinations(cues)
        }

        // Plain text fallback if response had only "text"
        val plain = root.optString("text", "").trim()
        if (plain.isNotEmpty()) {
            return filterHallucinations(splitSegmentIntoShortCues(plain, offsetMs, offsetMs + (plain.length * 65L).coerceAtLeast(2000L)))
        }
        return emptyList()
    }

    /** Parses Gemini / LLM JSON transcript output (tolerates markdown code fences). */
    fun parseLlmTranscriptJson(rawText: String, offsetMs: Long = 0L): List<SubtitleCue> {
        val jsonBlock = extractJsonArray(rawText) ?: return emptyList()
        val arr = runCatching { JSONArray(jsonBlock) }.getOrNull() ?: return emptyList()
        val out = mutableListOf<SubtitleCue>()
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val text = obj.optString("text", "").trim()
            if (text.isEmpty()) continue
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
            out += splitSegmentIntoShortCues(text, startMs, endMs)
        }
        return filterHallucinations(out)
    }

    /** Groups word-level timestamps into readable, punchy Shorts/Reels cues (2–5 words or <= 32 chars). */
    fun groupWordsIntoCues(words: List<SubtitleWord>, maxChars: Int = 32, maxDurationMs: Long = 3200L): List<SubtitleCue> {
        if (words.isEmpty()) return emptyList()
        val cues = mutableListOf<SubtitleCue>()
        val bucket = mutableListOf<SubtitleWord>()
        var charLen = 0

        fun flush() {
            if (bucket.isEmpty()) return
            val text = bucket.joinToString(" ") { it.text }.replace(Regex("\\s+([,.!?;:])"), "$1").trim()
            if (text.isNotEmpty()) {
                cues += SubtitleCue(
                    startMs = bucket.first().startMs,
                    endMs = bucket.last().endMs.coerceAtLeast(bucket.first().startMs + 250L),
                    text = text,
                    words = bucket.toList()
                )
            }
            bucket.clear()
            charLen = 0
        }

        for (w in words) {
            val gap = if (bucket.isNotEmpty()) w.startMs - bucket.last().endMs else 0L
            val nextDur = if (bucket.isNotEmpty()) w.endMs - bucket.first().startMs else 0L
            val nextLen = if (bucket.isEmpty()) w.text.length else charLen + 1 + w.text.length

            if (bucket.isNotEmpty() && (gap > 650L || nextLen > maxChars || nextDur > maxDurationMs || bucket.size >= 5)) {
                flush()
            }
            bucket += w
            charLen = if (bucket.size == 1) w.text.length else charLen + 1 + w.text.length

            val lastChar = w.text.lastOrNull()
            if (lastChar == '.' || lastChar == '!' || lastChar == '?' || (lastChar == ',' && bucket.size >= 3)) {
                flush()
            }
        }
        flush()
        return cues
    }

    /** Splits a long multi-sentence segment proportionally into clean short cues with approximate word timings. */
    fun splitSegmentIntoShortCues(text: String, startMs: Long, endMs: Long, maxChars: Int = 34): List<SubtitleCue> {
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
        return groupWordsIntoCues(timedWords, maxChars = maxChars)
    }

    /** Removes Whisper silent-interval hallucination strings and 3x consecutive identical phrase loops. */
    fun filterHallucinations(cues: List<SubtitleCue>): List<SubtitleCue> {
        val out = mutableListOf<SubtitleCue>()
        var repeatCount = 0
        var lastNorm = ""
        for (cue in cues) {
            val norm = cue.text.lowercase(Locale("tr", "TR")).trim()
            if (norm.isEmpty()) continue
            if (knownHallucinations.any { norm == it || (norm.length <= it.length + 4 && norm.contains(it)) }) {
                continue
            }
            if (norm == lastNorm) {
                repeatCount++
                if (repeatCount >= 2) continue // Drop 3rd+ consecutive identical Whisper hallucination loop
            } else {
                repeatCount = 0
                lastNorm = norm
            }
            out += cue
        }
        return out
    }

    /** Extracts cues overlapping [clipStartMs, clipEndMs] and rebases all timestamps to clip-local 0..duration. */
    fun sliceForClip(globalCues: List<SubtitleCue>, clipStartMs: Long, clipEndMs: Long): List<SubtitleCue> {
        val clipDur = (clipEndMs - clipStartMs).coerceAtLeast(0L)
        if (clipDur == 0L) return emptyList()
        return globalCues.mapNotNull { cue ->
            if (cue.endMs <= clipStartMs || cue.startMs >= clipEndMs) return@mapNotNull null
            val relStart = (cue.startMs - clipStartMs).coerceIn(0L, clipDur)
            val relEnd = (cue.endMs - clipStartMs).coerceIn(relStart + 120L, clipDur)
            if (relEnd <= relStart) return@mapNotNull null
            val relWords = cue.words.mapNotNull { w ->
                if (w.endMs <= clipStartMs || w.startMs >= clipEndMs) null
                else SubtitleWord(
                    text = w.text,
                    startMs = (w.startMs - clipStartMs).coerceIn(0L, clipDur),
                    endMs = (w.endMs - clipStartMs).coerceIn(0L, clipDur)
                )
            }
            cue.copy(startMs = relStart, endMs = relEnd, words = relWords)
        }.sortedBy { it.startMs }
    }

    fun toSrt(cues: List<SubtitleCue>, useTranslated: Boolean = false): String = buildString {
        cues.sortedBy { it.startMs }.forEachIndexed { idx, cue ->
            val content = if (useTranslated && !cue.translatedText.isNullOrBlank()) cue.translatedText else cue.text
            append(idx + 1).append('\n')
            append(formatSrtTime(cue.startMs)).append(" --> ").append(formatSrtTime(cue.endMs)).append('\n')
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
                out += SubtitleCue(startMs = start, endMs = end, text = text)
            }
        }
        return out.sortedBy { it.startMs }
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
