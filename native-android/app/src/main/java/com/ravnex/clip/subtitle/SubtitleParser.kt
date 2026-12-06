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

    private const val MIN_READABLE_CUE_MS = 120L
    private const val MIN_WORD_VISIBLE_MS = 20L
    private const val MIN_INTER_CUE_GAP_MS = 20L

    fun parseWhisperVerboseJson(rawJson: String, offsetMs: Long = 0L): List<SubtitleCue> {
        val safeOffset = offsetMs.coerceAtLeast(0L)
        val root = runCatching { JSONObject(rawJson) }.getOrNull() ?: return emptyList()
        val wordsArr = root.optJSONArray("words")
        if (wordsArr != null && wordsArr.length() > 0) {
            val words = mutableListOf<SubtitleWord>()
            for (i in 0 until wordsArr.length()) {
                val obj = wordsArr.optJSONObject(i) ?: continue
                val w = obj.optString("word", "").trim()
                if (w.isEmpty()) continue
                val rawStartSec = obj.optDouble("start", Double.NaN)
                val rawEndSec = obj.optDouble("end", Double.NaN)
                if (!rawStartSec.isFinite() || rawStartSec < 0.0) continue
                val start = (rawStartSec * 1000.0).toLong().coerceAtLeast(0L) + safeOffset
                val end = if (rawEndSec.isFinite() && rawEndSec >= rawStartSec) {
                    ((rawEndSec * 1000.0).toLong() + safeOffset).coerceAtLeast(start + 40L)
                } else {
                    start + 120L
                }
                words += SubtitleWord(w, start, end)
            }
            if (words.isNotEmpty()) {
                return filterHallucinations(groupWordsIntoCues(words.sortedBy { it.startMs }, hasRealWordTimestamps = true))
            }
        }

        val segArr = root.optJSONArray("segments")
        if (segArr != null && segArr.length() > 0) {
            val cues = mutableListOf<SubtitleCue>()
            for (i in 0 until segArr.length()) {
                val seg = segArr.optJSONObject(i) ?: continue
                val text = seg.optString("text", "").trim()
                val noSpeechProb = seg.optDouble("no_speech_prob", 0.0)
                if (text.isEmpty() || (noSpeechProb.isFinite() && noSpeechProb > 0.85)) continue
                val rawStartSec = seg.optDouble("start", Double.NaN)
                val rawEndSec = seg.optDouble("end", Double.NaN)
                if (!rawStartSec.isFinite() || rawStartSec < 0.0) continue
                val start = (rawStartSec * 1000.0).toLong().coerceAtLeast(0L) + safeOffset
                val end = if (rawEndSec.isFinite() && rawEndSec > rawStartSec) {
                    ((rawEndSec * 1000.0).toLong() + safeOffset).coerceAtLeast(start + 120L)
                } else {
                    start + 1500L
                }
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
                    safeOffset,
                    safeOffset + (plain.length * 65L).coerceAtLeast(2000L),
                    hasRealWordTimestamps = false
                )
            )
        }
        return emptyList()
    }

    fun parseLlmTranscriptJson(rawText: String, offsetMs: Long = 0L): List<SubtitleCue> {
        val safeOffset = offsetMs.coerceAtLeast(0L)
        val jsonBlock = extractJsonArray(rawText) ?: return emptyList()
        val arr = runCatching { JSONArray(jsonBlock) }.getOrNull() ?: return emptyList()
        val out = mutableListOf<SubtitleCue>()
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val text = obj.optString("text", "").trim()
            if (text.isEmpty()) continue
            val speaker = obj.optString("speaker", "").trim().ifBlank { null }
            val startRaw = when {
                obj.has("startMs") -> obj.optDouble("startMs", Double.NaN)
                obj.has("start_ms") -> obj.optDouble("start_ms", Double.NaN)
                else -> obj.optDouble("start", Double.NaN) * 1000.0
            }
            val endRaw = when {
                obj.has("endMs") -> obj.optDouble("endMs", Double.NaN)
                obj.has("end_ms") -> obj.optDouble("end_ms", Double.NaN)
                else -> obj.optDouble("end", Double.NaN) * 1000.0
            }
            if (!startRaw.isFinite() || !endRaw.isFinite() || startRaw < 0.0 || endRaw <= startRaw) continue
            val startMs = startRaw.toLong() + safeOffset
            val endMs = endRaw.toLong() + safeOffset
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
        val validWords = words.filter { it.text.isNotBlank() && it.startMs >= 0L && it.endMs > it.startMs }
            .sortedBy { it.startMs }
        if (validWords.isEmpty()) return emptyList()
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

        for (w in validWords) {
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
                endMs = b.last().endMs.coerceAtLeast(b.first().startMs + MIN_READABLE_CUE_MS),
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
        val safeStart = startMs.coerceAtLeast(0L)
        val safeEnd = endMs.coerceAtLeast(safeStart)
        val words = text.replace(Regex("\\s+"), " ").trim().split(' ').filter { it.isNotEmpty() }
        if (words.isEmpty() || safeEnd <= safeStart) return emptyList()
        val totalDur = (safeEnd - safeStart).coerceAtLeast(MIN_READABLE_CUE_MS)
        val totalWeight = words.sumOf { it.length.coerceAtLeast(2) }.toDouble()
        var cursor = safeStart.toDouble()
        val timedWords = words.mapIndexed { idx, w ->
            val share = (w.length.coerceAtLeast(2) / totalWeight) * totalDur
            val ws = cursor.toLong().coerceIn(safeStart, safeStart + totalDur - 1L)
            cursor += share
            val we = if (idx == words.lastIndex) {
                (safeStart + totalDur).coerceAtLeast(ws + 1L)
            } else {
                cursor.toLong().coerceIn(ws + 1L, safeStart + totalDur)
            }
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
        if (cues.size <= 1) return enforceNonOverlapping(cues)
        val tr = Locale.forLanguageTag("tr-TR")
        val sorted = cues.filter { it.text.isNotBlank() && it.endMs > it.startMs }.sortedBy { it.startMs }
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

    /**
     * V4.5 Strict Monotonic Non-Overlapping Cue & Word Sanitizer:
     *  - Drops reversed, blank, or zero-duration cues without throwing.
     *  - Guarantees strict `[0 <= startMs < endMs <= maxEndMs]` when [maxEndMs] is bounded.
     *  - Guarantees `>= MIN_INTER_CUE_GAP_MS` separation between consecutive cues.
     *  - Guarantees EVERY surviving `SubtitleWord` is strictly chronological, non-overlapping,
     *    positive-duration, and strictly contained within `[cue.startMs, cue.endMs]`!
     */
    fun enforceNonOverlapping(cues: List<SubtitleCue>, maxEndMs: Long? = null): List<SubtitleCue> {
        if (cues.isEmpty()) return emptyList()
        if (maxEndMs != null && maxEndMs <= 0L) return emptyList()

        val cleaned = cues.mapNotNull { raw ->
            if (raw.text.isBlank()) return@mapNotNull null
            val s = raw.startMs.coerceAtLeast(0L)
            val e = if (maxEndMs != null) raw.endMs.coerceAtMost(maxEndMs) else raw.endMs
            if (e <= s) return@mapNotNull null
            if (maxEndMs != null && s >= maxEndMs) return@mapNotNull null
            raw.copy(startMs = s, endMs = e)
        }.sortedWith(compareBy<SubtitleCue> { it.startMs }.thenBy { it.endMs })

        val out = mutableListOf<SubtitleCue>()
        for (raw in cleaned) {
            var c = raw
            val prev = out.lastOrNull()
            if (prev != null && c.startMs < prev.endMs + MIN_INTER_CUE_GAP_MS) {
                val maxPrevEnd = (c.startMs - MIN_INTER_CUE_GAP_MS)
                val fixedPrevEnd = if (maxPrevEnd >= prev.startMs + 80L) {
                    minOf(prev.endMs, maxPrevEnd)
                } else {
                    prev.endMs
                }
                if (fixedPrevEnd != prev.endMs) {
                    out[out.lastIndex] = clampWordsToCue(prev.copy(endMs = fixedPrevEnd))
                }
                val activePrevEnd = out.last().endMs
                val fixedStart = maxOf(c.startMs, activePrevEnd + MIN_INTER_CUE_GAP_MS)
                if (maxEndMs != null && fixedStart >= maxEndMs) continue
                if (c.endMs - fixedStart < 80L) {
                    // Squeezed completely inside/under previous cue -> drop unreadable sliver instead of fabricating timestamps
                    continue
                }
                c = c.copy(startMs = fixedStart)
            }
            if (c.endMs <= c.startMs) continue
            out += clampWordsToCue(c)
        }
        return out
    }

    /**
     * Strictly clamps words inside `[cue.startMs, cue.endMs]` in chronological, non-overlapping order.
     * NEVER extends a word past `cue.endMs` and NEVER throws on short/reversed cues!
     */
    private fun clampWordsToCue(cue: SubtitleCue): SubtitleCue {
        if (cue.words.isEmpty() || cue.endMs <= cue.startMs) return cue.copy(words = emptyList())
        val valid = cue.words.filter { it.text.isNotBlank() && it.endMs > it.startMs }
            .sortedWith(compareBy<SubtitleWord> { it.startMs }.thenBy { it.endMs })
        if (valid.isEmpty()) return cue.copy(words = emptyList())

        val fixed = mutableListOf<SubtitleWord>()
        var cursor = cue.startMs
        for (w in valid) {
            if (cursor >= cue.endMs) break
            // First intersect raw word with [cue.startMs, cue.endMs]
            var ws = w.startMs.coerceIn(cue.startMs, cue.endMs)
            val we = w.endMs.coerceIn(cue.startMs, cue.endMs)
            if (we <= ws) continue

            if (ws < cursor) {
                // Slightly overlapping consecutive ASR words: pull previous word's end back if safe, else advance ws
                val prev = fixed.lastOrNull()
                if (prev != null && ws > prev.startMs) {
                    fixed[fixed.lastIndex] = prev.copy(endMs = ws)
                } else {
                    ws = cursor
                }
            }
            if (we <= ws || ws >= cue.endMs) continue
            val clampedEnd = we.coerceAtMost(cue.endMs)
            if (clampedEnd <= ws) continue
            fixed += w.copy(startMs = ws, endMs = clampedEnd)
            cursor = clampedEnd
        }
        return cue.copy(words = fixed)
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

    /**
     * V4.5 Crash-Proof Clip Subtitle Slicer (Fixes real-device crash `5_E9944F`: 44600/44680):
     *  1. Strictly intersects cue & per-word intervals with `[clipStartMs, clipEndMs]` FIRST.
     *  2. NEVER imposes a minimum duration that exceeds `clipDur` (`coerceIn(relStart + 160, clipDur)` REMOVED!).
     *  3. NEVER fabricates fake timestamps beyond `clipDur` just to avoid exceptions.
     *  4. Cleanly drops unreadable boundary slivers (`< MIN_READABLE_CUE_MS = 120 ms` or 0 surviving words)
     *     while keeping valid short tail cues (`120..159 ms`, `160 ms`, `180 ms`, etc.) truncated to `clipDur`.
     *  5. Guarantees identical sanitized monotonic cue & word intervals for SRT, WebVTT, and GPU render!
     */
    fun sliceForClip(
        globalCues: List<SubtitleCue>,
        clipStartMs: Long,
        clipEndMs: Long,
        sourcePtsOriginMs: Long = 0L
    ): List<SubtitleCue> {
        val mapper = TimelineClockMapper(clipStartMs = clipStartMs, clipEndMs = clipEndMs, sourcePtsOriginMs = sourcePtsOriginMs)
        val clipDur = mapper.clipDurationMs
        if (clipDur <= 0L || globalCues.isEmpty()) return emptyList()

        val sliced = globalCues.mapNotNull { cue ->
            if (cue.text.isBlank()) return@mapNotNull null

            // Recover safe source cue bounds (skip reversed/corrupt cues gracefully)
            val validSrcWords = cue.words.filter { it.text.isNotBlank() && it.startMs >= 0L && it.endMs > it.startMs }
                .sortedWith(compareBy<SubtitleWord> { it.startMs }.thenBy { it.endMs })
            val srcStart = if (cue.startMs >= 0L && cue.endMs > cue.startMs) {
                if (cue.hasRealWordTimestamps && validSrcWords.isNotEmpty() && validSrcWords.first().startMs > cue.startMs + 60L) {
                    // V4.8 P0: Never let a stale cue.startMs display ghost text before the first real word!
                    validSrcWords.first().startMs
                } else {
                    cue.startMs
                }
            } else if (validSrcWords.isNotEmpty()) {
                validSrcWords.first().startMs
            } else {
                return@mapNotNull null
            }
            val srcEnd = if (cue.endMs > srcStart) {
                cue.endMs
            } else if (validSrcWords.isNotEmpty() && validSrcWords.last().endMs > srcStart) {
                validSrcWords.last().endMs
            } else {
                return@mapNotNull null
            }

            // 1. Check strict overlap with [clipStartMs, clipEndMs]
            if (srcEnd <= clipStartMs || srcStart >= clipEndMs) return@mapNotNull null

            var relStart = mapper.sourceToClipMs(srcStart).coerceIn(0L, clipDur)
            var relEnd = mapper.sourceToClipMs(srcEnd).coerceIn(relStart, clipDur)
            if (relEnd <= relStart) return@mapNotNull null

            // 2. Intersect words strictly with [clipStartMs, clipEndMs] — drop reversed/outside/micro-sliver words
            val relWords = validSrcWords.mapNotNull { w ->
                if (w.endMs <= clipStartMs || w.startMs >= clipEndMs) return@mapNotNull null
                val ws = mapper.sourceToClipMs(w.startMs).coerceIn(0L, clipDur)
                val we = mapper.sourceToClipMs(w.endMs).coerceIn(ws, clipDur)
                if (we - ws < MIN_WORD_VISIBLE_MS) return@mapNotNull null
                SubtitleWord(text = w.text, startMs = ws, endMs = we)
            }

            // If original cue had word timings and ZERO valid words survived inside clip -> drop ghost sliver
            if (cue.words.isNotEmpty() && relWords.isEmpty()) return@mapNotNull null

            // 3. Always lock word-timed cue onset to its first surviving real word (prevents pre-speech ghost text!),
            //    and rebuild text cleanly when sliced mid-cue at a clip boundary.
            val isPartiallySliced = validSrcWords.isNotEmpty() && relWords.isNotEmpty() && relWords.size < validSrcWords.size
            if (relWords.isNotEmpty() && (isPartiallySliced || cue.hasRealWordTimestamps)) {
                relStart = maxOf(relStart, relWords.first().startMs).coerceIn(0L, clipDur)
                if (isPartiallySliced) {
                    relEnd = minOf(relEnd, relWords.last().endMs).coerceIn(relStart, clipDur)
                }
            }
            val syncedText = if (isPartiallySliced) {
                relWords.joinToString(" ") { it.text }.replace(Regex("\\s+([,.!?;:…])"), "$1").trim()
            } else {
                cue.text.trim()
            }

            // 4. Verify positive readable duration strictly inside [0, clipDur] (drop unreadable < 120ms boundary slivers!)
            if (syncedText.isBlank() || (relEnd - relStart) < MIN_READABLE_CUE_MS) return@mapNotNull null

            // Preserve translatedText only if whole cue survived (partial boundary slice shouldn't misalign full translation)
            val syncedTranslation = if (isPartiallySliced) null else cue.translatedText
            clampWordsToCue(
                cue.copy(
                    startMs = relStart,
                    endMs = relEnd,
                    text = syncedText,
                    translatedText = syncedTranslation,
                    words = relWords,
                    originCueId = cue.originCueId.ifBlank { cue.id }
                )
            )
        }
        return enforceNonOverlapping(sliced, maxEndMs = clipDur)
    }

    fun toSrt(cues: List<SubtitleCue>, useTranslated: Boolean = false): String =
        toSrtForMode(
            cues = cues,
            mode = if (useTranslated) com.ravnex.clip.model.TranslationDisplayMode.TRANSLATED_ONLY
            else com.ravnex.clip.model.TranslationDisplayMode.ORIGINAL_ONLY,
            allowOriginalFallbackOnMissingTranslation = true
        )

    fun toSrtForMode(
        cues: List<SubtitleCue>,
        mode: com.ravnex.clip.model.TranslationDisplayMode,
        allowOriginalFallbackOnMissingTranslation: Boolean = false
    ): String = buildString {
        var idx = 1
        enforceNonOverlapping(cues).forEach { cue ->
            val content = resolveExportLineForMode(cue, mode, allowOriginalFallbackOnMissingTranslation)
            if (content.isNotBlank()) {
                append(idx++).append('\n')
                append(formatSrtTime(cue.startMs)).append(" --> ").append(formatSrtTime(cue.endMs)).append('\n')
                append(content).append("\n\n")
            }
        }
    }

    /** Exports valid UTF-8 WebVTT with strictly monotonic, clip-relative zero-based timestamps. */
    fun toVtt(cues: List<SubtitleCue>, useTranslated: Boolean = false): String =
        toVttForMode(
            cues = cues,
            mode = if (useTranslated) com.ravnex.clip.model.TranslationDisplayMode.TRANSLATED_ONLY
            else com.ravnex.clip.model.TranslationDisplayMode.ORIGINAL_ONLY,
            allowOriginalFallbackOnMissingTranslation = true
        )

    fun toVttForMode(
        cues: List<SubtitleCue>,
        mode: com.ravnex.clip.model.TranslationDisplayMode,
        allowOriginalFallbackOnMissingTranslation: Boolean = false
    ): String = buildString {
        append("WEBVTT\n\n")
        var idx = 1
        enforceNonOverlapping(cues).forEach { cue ->
            val content = resolveExportLineForMode(cue, mode, allowOriginalFallbackOnMissingTranslation)
            if (content.isNotBlank()) {
                append(idx++).append('\n')
                append(formatVttTime(cue.startMs)).append(" --> ").append(formatVttTime(cue.endMs)).append('\n')
                append(content).append("\n\n")
            }
        }
    }

    private fun resolveExportLineForMode(
        cue: SubtitleCue,
        mode: com.ravnex.clip.model.TranslationDisplayMode,
        allowOriginalFallback: Boolean
    ): String = when (mode) {
        com.ravnex.clip.model.TranslationDisplayMode.ORIGINAL_ONLY -> cue.text.trim()
        com.ravnex.clip.model.TranslationDisplayMode.TRANSLATED_ONLY -> {
            val tr = cue.translatedText?.trim().orEmpty()
            if (tr.isNotEmpty()) tr else if (allowOriginalFallback) cue.text.trim() else ""
        }
        com.ravnex.clip.model.TranslationDisplayMode.DUAL_BILINGUAL -> {
            val orig = cue.text.trim()
            val tr = cue.translatedText?.trim().orEmpty()
            if (tr.isNotEmpty() && !tr.equals(orig, ignoreCase = true)) "$orig\n$tr" else orig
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
            val rawEnd = toMs(g[5], g[6], g[7], g[8])
            if (rawEnd <= start) continue
            val text = lines.drop(matchLineIdx + 1).joinToString(" ").trim()
            if (text.isNotEmpty()) {
                // Imported SRT has cue-level timestamps only -> estimated word timing!
                out += SubtitleCue(startMs = start, endMs = rawEnd, text = text, hasRealWordTimestamps = false)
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
            val rawEnd = toMs(g[5].ifBlank { "00" }, g[6], g[7], g[8])
            if (rawEnd <= start) continue
            val text = lines.drop(matchIdx + 1).joinToString(" ")
                .replace(Regex("<[^>]+>"), "")
                .trim()
            if (text.isNotEmpty()) {
                out += SubtitleCue(startMs = start, endMs = rawEnd, text = text, hasRealWordTimestamps = false)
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
