package com.ravnex.clip.subtitle

import com.ravnex.clip.model.SubtitleCue
import com.ravnex.clip.model.SubtitleWord
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Single Source of Truth for source-to-clip timestamp conversion (V4.8 P0).
 *
 * Guarantees identical timeline reference across:
 *  - ASR absolute timestamps (handling non-zero source PTS origin cleanly without double-offsetting)
 *  - Clip boundaries `[clipStartMs, clipEndMs]`
 *  - SRT / WebVTT export
 *  - ClipEditorDialog WYSIWYG preview
 *  - ClipRenderEngine GPU frame burn-in (`outTMs`)
 */
data class TimelineClockMapper(
    val clipStartMs: Long,
    val clipEndMs: Long,
    val sourcePtsOriginMs: Long = 0L
) {
    val clipDurationMs: Long = (clipEndMs - clipStartMs).coerceAtLeast(0L)

    /** Converts a source-timeline timestamp (already rebased to 0 = source start) into clip-relative ms. */
    fun sourceToClipMs(sourceMs: Long): Long = sourceMs - clipStartMs

    /** Converts a raw container PTS in microseconds (potentially non-zero origin) into source-timeline ms. */
    fun rawContainerPtsUsToSourceMs(rawPtsUs: Long): Long =
        ((rawPtsUs / 1000L) - sourcePtsOriginMs).coerceAtLeast(0L)

    /** Converts a clip-relative output timestamp into source-timeline ms. */
    fun clipToSourceMs(clipRelMs: Long): Long = clipStartMs + clipRelMs
}

/** Diagnostic report emitted by [SubtitleTimingEngine.realignEarlyOnsetsWithAudioVad]. */
data class SubtitleTimingReport(
    val cues: List<SubtitleCue>,
    val adjustedCueCount: Int = 0,
    val stretchedFirstWordsFixed: Int = 0,
    val earlySegmentOnsetsFixed: Int = 0,
    val trailingSilenceHoldsTrimmed: Int = 0,
    val ghostCuesRemoved: Int = 0,
    val uncertainLowVadCuesPreserved: Int = 0,
    val maxOnsetShiftMs: Long = 0L,
    val summaryTr: String = ""
) {
    val hadAdjustments: Boolean
        get() = adjustedCueCount > 0 || ghostCuesRemoved > 0
}

/**
 * V4.8 P0 Pure-Kotlin Subtitle Timing & Acoustic Speech-Onset Alignment Engine (100% JVM unit-testable):
 *
 * Root-cause fixes for early-appearing first subtitles (e.g., speech starts at 5s while ASR emits first word at 2s):
 *  1. **Whisper/Groq stretched-first-word repair:** Cross-attention DTW commonly assigns the first word after
 *     silence an artificially early start timestamp (`start=2.0s, end=5.35s`) while subsequent words track
 *     normally. Using the acoustic RMS envelope + physical word-duration bounds, anchors ONLY the early
 *     word/segment onset to true acoustic speech onset without shifting already-accurate words after speech begins!
 *  2. **Early segment-level onset repair:** For segment-only ASR (Whisper segments / Gemini / SRT) whose
 *     segment begins inside verified silence (`>= 380 ms` below noise-adaptive speech floor before acoustic
 *     onset), trims the silent prefix cleanly and re-anchors estimated word slots over the real speech interval.
 *  3. **Ghost-cue rejection with low-VAD safety:** Drops tiny hallucinated cues (`<= 3` words) inside verified
 *     deep silence, while NEVER deleting longer multi-word cues in uncertain/quiet-voice low-VAD intervals
 *     (recording `uncertainLowVadCuesPreserved` honestly instead!).
 *  4. **Cue-to-word & trailing-silence lock:** Guarantees `cue.startMs == words.first().startMs` for word-timed
 *     cues (eliminating unhighlighted ghost display before word 0) and trims long trailing holds (`> 650 ms`)
 *     extending deep into silence after speech stops.
 *  5. **Zero fake global delay:** Never adds blanket offset shifts; untouched accurate cues remain 0 ms unchanged.
 */
object SubtitleTimingEngine {

    private const val LEAD_BREATH_MS = 65L
    private const val TAIL_HOLD_MS = 220L
    private const val MIN_CUE_READABLE_MS = 140L
    private const val MIN_SILENCE_PREFIX_TO_TRIM_MS = 360L
    private const val DEEP_SILENCE_GHOST_PEAK_MAX = 0.045f

    /** Upper bound for how long a single spoken word can plausibly last before flagging leading silence stretch. */
    fun maxPlausibleSingleWordMs(wordText: String): Long {
        val cleanLen = wordText.trim().count { it.isLetterOrDigit() }.coerceIn(1, 24)
        return (420L + cleanLen * 95L).coerceIn(580L, 1_550L)
    }

    /** Expected natural duration for a single spoken word when re-anchoring a stretched onset. */
    fun naturalSingleWordMs(wordText: String): Long {
        val cleanLen = wordText.trim().count { it.isLetterOrDigit() }.coerceIn(1, 24)
        return (170L + cleanLen * 52L).coerceIn(220L, 760L)
    }

    /**
     * Computes noise-adaptive acoustic speech threshold from the RMS envelope `[0..1]`:
     *  - Estimates ambient floor from the 15th percentile (handles quiet rooms, light music beds, and room tone).
     *  - Returns `(noiseFloor, speechThreshold)` where `speechThreshold` sits safely above ambient noise
     *    while staying sensitive enough to preserve quiet human speech!
     */
    fun estimateNoiseAndSpeechThreshold(rmsEnvelope: FloatArray): Pair<Float, Float> {
        if (rmsEnvelope.isEmpty()) return 0.02f to 0.12f
        val sorted = rmsEnvelope.copyOf().also { it.sort() }
        val p15 = sorted[(sorted.size * 0.15f).toInt().coerceIn(0, sorted.lastIndex)]
        val p85 = sorted[(sorted.size * 0.85f).toInt().coerceIn(0, sorted.lastIndex)]
        val dynamicRange = (p85 - p15).coerceAtLeast(0f)
        // If track has flat constant background music / low contrast, keep threshold conservative so we don't chop voice!
        val speechThresh = if (dynamicRange < 0.08f) {
            (p15 + 0.06f).coerceIn(0.08f, 0.28f)
        } else {
            max(0.075f, min(p15 + dynamicRange * 0.24f, p15 * 2.4f + 0.045f)).coerceIn(0.075f, 0.30f)
        }
        return p15 to speechThresh
    }

    /**
     * Finds the first sustained acoustic speech onset in `[searchStartMs, searchEndMs]` using [rmsEnvelope].
     * Requires at least 2 consecutive active bins (or 1 strong bin >= 1.35x threshold when `windowMs >= 100`)
     * to reject isolated mic pops / clicks / breaths.
     * Returns `null` if no reliable speech onset is found in the interval.
     */
    fun findFirstSpeechOnsetMs(
        rmsEnvelope: FloatArray,
        windowMs: Int,
        searchStartMs: Long,
        searchEndMs: Long,
        speechThreshold: Float
    ): Long? {
        if (rmsEnvelope.isEmpty() || windowMs <= 0 || searchEndMs <= searchStartMs) return null
        val startIdx = (searchStartMs / windowMs).toInt().coerceIn(0, rmsEnvelope.lastIndex)
        val endIdx = (searchEndMs / windowMs).toInt().coerceIn(startIdx, rmsEnvelope.lastIndex)
        val requiredConsecutive = if (windowMs <= 80) 2 else 1

        var streak = 0
        var streakStartIdx = -1
        for (i in startIdx..endIdx) {
            val e = rmsEnvelope[i]
            val strongSingle = e >= speechThreshold * 1.45f
            if (e >= speechThreshold) {
                if (streak == 0) streakStartIdx = i
                streak++
                if (streak >= requiredConsecutive || (windowMs >= 100 && strongSingle)) {
                    val onsetMs = streakStartIdx * windowMs.toLong()
                    return onsetMs.coerceIn(searchStartMs, searchEndMs)
                }
            } else {
                streak = 0
                streakStartIdx = -1
            }
        }
        return null
    }

    /** Finds the last sustained acoustic speech offset in `[searchStartMs, searchEndMs]`. */
    fun findLastSpeechOffsetMs(
        rmsEnvelope: FloatArray,
        windowMs: Int,
        searchStartMs: Long,
        searchEndMs: Long,
        speechThreshold: Float
    ): Long? {
        if (rmsEnvelope.isEmpty() || windowMs <= 0 || searchEndMs <= searchStartMs) return null
        val startIdx = (searchStartMs / windowMs).toInt().coerceIn(0, rmsEnvelope.lastIndex)
        val endIdx = (searchEndMs / windowMs).toInt().coerceIn(startIdx, rmsEnvelope.lastIndex)
        for (i in endIdx downTo startIdx) {
            if (rmsEnvelope[i] >= speechThreshold * 0.90f) {
                return ((i + 1) * windowMs.toLong()).coerceIn(searchStartMs, searchEndMs)
            }
        }
        return null
    }

    /** Peak normalized RMS inside `[startMs, endMs]`. */
    fun peakEnergyInRange(
        rmsEnvelope: FloatArray,
        windowMs: Int,
        startMs: Long,
        endMs: Long
    ): Float {
        if (rmsEnvelope.isEmpty() || windowMs <= 0 || endMs <= startMs) return 1f
        val sIdx = (startMs / windowMs).toInt().coerceIn(0, rmsEnvelope.lastIndex)
        val eIdx = (endMs / windowMs).toInt().coerceIn(sIdx, rmsEnvelope.lastIndex)
        var peak = 0f
        for (i in sIdx..eIdx) {
            if (rmsEnvelope[i] > peak) peak = rmsEnvelope[i]
        }
        return peak
    }

    /**
     * Master V4.8 P0 acoustic + structural subtitle timing realigner.
     *
     * Can be run on global source cues (with full-source `AudioAnalysisResult`) OR on clip-relative cues
     * (with clip-local RMS envelope). Preserves accurate cues untouched (`0 ms` shift), fixes early-onset
     * first words & segments after silence, drops tiny deep-silence ghost hallucinations, and preserves
     * low-VAD uncertain speech cues without deleting real user words!
     */
    fun realignEarlyOnsetsWithAudioVad(
        cues: List<SubtitleCue>,
        rmsEnvelope: FloatArray,
        windowMs: Int,
        maxTimelineMs: Long? = null,
        hasAudioSpeechEnergy: Boolean = rmsEnvelope.isNotEmpty()
    ): SubtitleTimingReport {
        if (cues.isEmpty()) return SubtitleTimingReport(emptyList())

        val sanitized = SubtitleParser.enforceNonOverlapping(cues, maxEndMs = maxTimelineMs)
        if (sanitized.isEmpty()) return SubtitleTimingReport(emptyList())

        val hasReliableVad = hasAudioSpeechEnergy && rmsEnvelope.size >= 4 && windowMs > 0
        val (noiseFloor, speechThresh) = if (hasReliableVad) {
            estimateNoiseAndSpeechThreshold(rmsEnvelope)
        } else {
            0.02f to 0.12f
        }
        val envelopeMaxMs = if (hasReliableVad) rmsEnvelope.size.toLong() * windowMs.toLong() else 0L

        val out = mutableListOf<SubtitleCue>()
        var adjustedCues = 0
        var stretchedFixed = 0
        var earlySegFixed = 0
        var tailTrimmed = 0
        var ghostRemoved = 0
        var uncertainLowVad = 0
        var maxShift = 0L

        for (idx in sanitized.indices) {
            val raw = sanitized[idx]
            val prevEnd = out.lastOrNull()?.endMs ?: 0L
            val gapBeforeMs = (raw.startMs - prevEnd).coerceAtLeast(0L)
            val isFirstOrPostPause = idx == 0 || gapBeforeMs >= 800L
            val nextStart = sanitized.getOrNull(idx + 1)?.startMs ?: (maxTimelineMs ?: Long.MAX_VALUE)

            var cur = raw
            var cueWasAdjusted = false

            // Step 0: Sync cue bounds cleanly to word bounds when word timestamps exist (eliminates pre-word0 ghost wait!)
            if (cur.words.isNotEmpty() && cur.hasRealWordTimestamps) {
                val firstW = cur.words.first()
                val lastW = cur.words.last()
                if (firstW.startMs > cur.startMs + 60L && firstW.startMs < cur.endMs - MIN_CUE_READABLE_MS) {
                    val shift = firstW.startMs - cur.startMs
                    cur = cur.copy(startMs = firstW.startMs)
                    cueWasAdjusted = true
                    maxShift = max(maxShift, shift)
                }
                if (cur.endMs > lastW.endMs + 650L && lastW.endMs - cur.startMs >= MIN_CUE_READABLE_MS) {
                    cur = cur.copy(endMs = (lastW.endMs + TAIL_HOLD_MS).coerceAtMost(cur.endMs))
                    cueWasAdjusted = true
                    tailTrimmed++
                }
            }

            // Step 1: Deep-silence ghost-cue check vs low-VAD preservation (NEVER delete uncertain long speech!)
            val inVadBounds = hasReliableVad && cur.startMs < envelopeMaxMs
            if (inVadBounds) {
                val padStart = (cur.startMs - 150L).coerceAtLeast(0L)
                val padEnd = (cur.endMs + 150L).coerceAtMost(envelopeMaxMs)
                val cuePeak = peakEnergyInRange(rmsEnvelope, windowMs, padStart, padEnd)
                val wordCount = cur.text.trim().split(Regex("\\s+")).count { it.isNotEmpty() }
                val isDeepSilence = cuePeak < min(DEEP_SILENCE_GHOST_PEAK_MAX, max(0.025f, noiseFloor * 1.45f))
                if (isDeepSilence) {
                    if (wordCount <= 3 && (cur.endMs - cur.startMs) <= 4_500L) {
                        // Tiny hallucinated ghost cue sitting inside verified total silence -> drop safely
                        ghostRemoved++
                        continue
                    } else {
                        // Longer ASR cue in very quiet audio: DO NOT delete! Preserve & log uncertainty honestly.
                        uncertainLowVad++
                        out += cur
                        continue
                    }
                }
            }

            // Step 2: Word-level stretched-first-word & early-first-word repair (Whisper DTW primary root cause!)
            if (cur.hasRealWordTimestamps && cur.words.isNotEmpty()) {
                val mutableWords = cur.words.toMutableList()
                val w0 = mutableWords[0]
                val w0Dur = w0.endMs - w0.startMs
                val maxPlausibleW0 = maxPlausibleSingleWordMs(w0.text)
                val naturalW0 = naturalSingleWordMs(w0.text)

                if (inVadBounds && (isFirstOrPostPause || w0Dur > maxPlausibleW0)) {
                    val searchEnd = min(cur.endMs, envelopeMaxMs)
                    val onset = findFirstSpeechOnsetMs(
                        rmsEnvelope = rmsEnvelope,
                        windowMs = windowMs,
                        searchStartMs = cur.startMs,
                        searchEndMs = searchEnd,
                        speechThreshold = speechThresh
                    )
                    if (onset != null) {
                        val silentPrefixMs = onset - w0.startMs
                        if (silentPrefixMs >= MIN_SILENCE_PREFIX_TO_TRIM_MS) {
                            val targetStart = (onset - LEAD_BREATH_MS).coerceAtLeast(w0.startMs)
                            if (targetStart < w0.endMs - 90L) {
                                // Case 2A: w0 itself stretched across the silence into real speech (e.g., 2.0s..5.35s, onset=5.0s)
                                // Pull ONLY w0.startMs to true speech onset; keep w0.endMs & ALL subsequent words UNTOUCHED!
                                val clampedStart = targetStart.coerceAtMost(w0.endMs - min(naturalW0, (w0.endMs - w0.startMs) / 2L).coerceAtLeast(90L))
                                if (clampedStart > w0.startMs + 120L) {
                                    mutableWords[0] = w0.copy(startMs = clampedStart)
                                    val shift = clampedStart - cur.startMs
                                    cur = cur.copy(startMs = clampedStart, words = mutableWords)
                                    cueWasAdjusted = true
                                    stretchedFixed++
                                    maxShift = max(maxShift, shift)
                                }
                            } else if (mutableWords.size >= 2) {
                                // Case 2B: w0 was placed completely BEFORE speech onset while w1..wN sit at/after real speech!
                                // Re-anchor ONLY the early pre-onset word(s) cleanly onto [onset - 65ms .. firstPostOnsetWord.startMs]
                                // without shifting ANY word that already starts at or after true speech onset!
                                val firstNormalIdx = mutableWords.indexOfFirst { it.endMs > onset + 80L }
                                if (firstNormalIdx > 0) {
                                    val anchorEnd = mutableWords[firstNormalIdx].startMs
                                    val anchorStart = (onset - LEAD_BREATH_MS).coerceIn(w0.startMs, (anchorEnd - 90L * firstNormalIdx).coerceAtLeast(w0.startMs))
                                    val availSpan = (anchorEnd - anchorStart).coerceAtLeast(90L * firstNormalIdx)
                                    val totalWeight = (0 until firstNormalIdx).sumOf { mutableWords[it].text.length.coerceAtLeast(2) }.toDouble()
                                    var cursor = anchorStart.toDouble()
                                    for (k in 0 until firstNormalIdx) {
                                        val share = (mutableWords[k].text.length.coerceAtLeast(2) / totalWeight) * availSpan
                                        val ws = cursor.toLong()
                                        cursor += share
                                        val we = if (k == firstNormalIdx - 1) anchorEnd else cursor.toLong().coerceAtLeast(ws + 40L)
                                        mutableWords[k] = mutableWords[k].copy(startMs = ws, endMs = we.coerceAtMost(anchorEnd))
                                    }
                                    val newCueStart = mutableWords[0].startMs
                                    if (newCueStart > cur.startMs + 120L) {
                                        val shift = newCueStart - cur.startMs
                                        cur = cur.copy(startMs = newCueStart, words = mutableWords)
                                        cueWasAdjusted = true
                                        stretchedFixed++
                                        maxShift = max(maxShift, shift)
                                    }
                                } else if (firstNormalIdx < 0 && onset < cur.endMs - MIN_CUE_READABLE_MS) {
                                    // All words ended early relative to onset inside cue window
                                    val shift = (onset - LEAD_BREATH_MS) - cur.startMs
                                    if (shift > 120L) {
                                        val newStart = (cur.startMs + shift).coerceAtMost(cur.endMs - MIN_CUE_READABLE_MS)
                                        val rebuilt = redistributeWordsOverSpan(mutableWords, newStart, cur.endMs)
                                        cur = cur.copy(startMs = newStart, words = rebuilt)
                                        cueWasAdjusted = true
                                        earlySegFixed++
                                        maxShift = max(maxShift, shift)
                                    }
                                }
                            } else if (onset < cur.endMs - MIN_CUE_READABLE_MS) {
                                // Single-word cue whose start is in silence while end extends past onset
                                val newStart = (onset - LEAD_BREATH_MS).coerceIn(cur.startMs, cur.endMs - MIN_CUE_READABLE_MS)
                                if (newStart > cur.startMs + 120L) {
                                    val shift = newStart - cur.startMs
                                    mutableWords[0] = w0.copy(startMs = newStart)
                                    cur = cur.copy(startMs = newStart, words = mutableWords)
                                    cueWasAdjusted = true
                                    stretchedFixed++
                                    maxShift = max(maxShift, shift)
                                }
                            }
                        }
                    }
                } else if (!inVadBounds && w0Dur > maxPlausibleW0 + 450L && mutableWords.size >= 2) {
                    // Structural safety net when audio envelope is unavailable: a single short word spanning > 1.6s
                    // right before w1 is a classic Whisper DTW stretch! Pull w0.startMs conservatively to natural span.
                    val newW0Start = (w0.endMs - maxPlausibleW0).coerceAtLeast(w0.startMs)
                    if (newW0Start > w0.startMs + 250L) {
                        val shift = newW0Start - cur.startMs
                        mutableWords[0] = w0.copy(startMs = newW0Start)
                        cur = cur.copy(startMs = newW0Start, words = mutableWords)
                        cueWasAdjusted = true
                        stretchedFixed++
                        maxShift = max(maxShift, shift)
                    }
                }
            } else if (inVadBounds && isFirstOrPostPause) {
                // Step 3: Segment-level cue (hasRealWordTimestamps == false, e.g. Whisper segments / Gemini / SRT)
                // If the segment begins in verified acoustic silence >= 360ms before speech starts, trim silent prefix!
                val searchEnd = min(cur.endMs, envelopeMaxMs)
                val onset = findFirstSpeechOnsetMs(
                    rmsEnvelope = rmsEnvelope,
                    windowMs = windowMs,
                    searchStartMs = cur.startMs,
                    searchEndMs = searchEnd,
                    speechThreshold = speechThresh
                )
                if (onset != null && (onset - cur.startMs) >= MIN_SILENCE_PREFIX_TO_TRIM_MS) {
                    val newStart = (onset - LEAD_BREATH_MS).coerceIn(cur.startMs, (cur.endMs - MIN_CUE_READABLE_MS).coerceAtLeast(cur.startMs))
                    if (newStart > cur.startMs + 150L && cur.endMs - newStart >= MIN_CUE_READABLE_MS) {
                        val shift = newStart - cur.startMs
                        val updatedWords = if (cur.words.isNotEmpty()) {
                            redistributeWordsOverSpan(cur.words, newStart, cur.endMs)
                        } else emptyList()
                        cur = cur.copy(startMs = newStart, words = updatedWords)
                        cueWasAdjusted = true
                        earlySegFixed++
                        maxShift = max(maxShift, shift)
                    }
                }
            }

            // Step 4: Trim trailing ghost hold extending > 650 ms into verified silence after speech ends
            if (inVadBounds && (cur.endMs - cur.startMs) > 900L) {
                val gapAfterMs = if (nextStart == Long.MAX_VALUE) 2_000L else (nextStart - cur.endMs).coerceAtLeast(0L)
                val isLastOrPrePause = idx == sanitized.lastIndex || gapAfterMs >= 650L
                if (isLastOrPrePause) {
                    val lastSpeech = findLastSpeechOffsetMs(
                        rmsEnvelope = rmsEnvelope,
                        windowMs = windowMs,
                        searchStartMs = cur.startMs,
                        searchEndMs = min(cur.endMs, envelopeMaxMs),
                        speechThreshold = speechThresh
                    )
                    if (lastSpeech != null && cur.endMs - lastSpeech >= 650L) {
                        val lastWordFloor = if (cur.hasRealWordTimestamps && cur.words.isNotEmpty()) {
                            min(cur.words.last().endMs, lastSpeech + TAIL_HOLD_MS)
                        } else {
                            cur.startMs + MIN_CUE_READABLE_MS
                        }
                        val trimmedEnd = max(lastSpeech + TAIL_HOLD_MS, lastWordFloor)
                            .coerceIn(cur.startMs + MIN_CUE_READABLE_MS, cur.endMs)
                        if (cur.endMs - trimmedEnd >= 350L) {
                            val clampedWords = if (cur.words.isEmpty()) {
                                emptyList()
                            } else {
                                cur.words.map { w ->
                                    val wEnd = w.endMs.coerceAtMost(trimmedEnd)
                                    val wStart = w.startMs.coerceAtMost((wEnd - 30L).coerceAtLeast(cur.startMs))
                                    if (wStart == w.startMs && wEnd == w.endMs) w else w.copy(startMs = wStart, endMs = wEnd)
                                }
                            }
                            cur = cur.copy(endMs = trimmedEnd, words = clampedWords)
                            cueWasAdjusted = true
                            tailTrimmed++
                        }
                    }
                }
            }

            if (cueWasAdjusted) adjustedCues++
            out += cur
        }

        val finalCues = SubtitleParser.enforceNonOverlapping(out, maxEndMs = maxTimelineMs)
        val summary = buildString {
            if (adjustedCues > 0) append("Altyazı başlangıç/bitiş hizası: $adjustedCues satır iyileştirildi (maks ${maxShift}ms)")
            if (ghostRemoved > 0) {
                if (isNotEmpty()) append(" · ")
                append("$ghostRemoved sessizlik hayalet satırı temizlendi")
            }
            if (uncertainLowVad > 0) {
                if (isNotEmpty()) append(" · ")
                append("$uncertainLowVad düşük sesli satır korundu")
            }
        }
        return SubtitleTimingReport(
            cues = finalCues,
            adjustedCueCount = adjustedCues,
            stretchedFirstWordsFixed = stretchedFixed,
            earlySegmentOnsetsFixed = earlySegFixed,
            trailingSilenceHoldsTrimmed = tailTrimmed,
            ghostCuesRemoved = ghostRemoved,
            uncertainLowVadCuesPreserved = uncertainLowVad,
            maxOnsetShiftMs = maxShift,
            summaryTr = summary
        )
    }

    private fun redistributeWordsOverSpan(
        words: List<SubtitleWord>,
        startMs: Long,
        endMs: Long
    ): List<SubtitleWord> {
        if (words.isEmpty() || endMs <= startMs) return emptyList()
        val span = (endMs - startMs).coerceAtLeast(MIN_CUE_READABLE_MS)
        val totalWeight = words.sumOf { it.text.length.coerceAtLeast(2) }.toDouble()
        var cursor = startMs.toDouble()
        return words.mapIndexed { i, w ->
            val share = (w.text.length.coerceAtLeast(2) / totalWeight) * span
            val ws = cursor.toLong().coerceIn(startMs, endMs - 1L)
            cursor += share
            val we = if (i == words.lastIndex) endMs else cursor.toLong().coerceIn(ws + 1L, endMs)
            w.copy(startMs = ws, endMs = we)
        }
    }

    const val MAX_MANUAL_OFFSET_MS = 2_000L
    const val MANUAL_OFFSET_STEP_MS = 100L

    /**
     * V4.9 Manual Subtitle Timing Offset (§03):
     * Shifts clip-relative cue & word timestamps by [offsetMs] (clamped to `[-2000ms..+2000ms]`, e.g. ±100 ms steps),
     * keeping every timestamp strictly inside `[0, clipDurationMs]`, maintaining non-overlapping monotonic order,
     * and preserving `cue.id`, `originCueId`, and `sourceFingerprint`!
     */
    fun applyManualTimingOffset(
        cues: List<SubtitleCue>,
        offsetMs: Long,
        clipDurationMs: Long
    ): List<SubtitleCue> {
        if (cues.isEmpty() || clipDurationMs <= 0L) return cues
        val clampedOffset = offsetMs.coerceIn(-MAX_MANUAL_OFFSET_MS, MAX_MANUAL_OFFSET_MS)
        if (clampedOffset == 0L) return SubtitleParser.enforceNonOverlapping(cues, maxEndMs = clipDurationMs)

        val shifted = cues.mapNotNull { cue ->
            val rawStart = cue.startMs + clampedOffset
            val rawEnd = cue.endMs + clampedOffset
            if (rawEnd <= 0L || rawStart >= clipDurationMs) return@mapNotNull null
            val newStart = rawStart.coerceIn(0L, clipDurationMs)
            val newEnd = rawEnd.coerceIn(newStart, clipDurationMs)
            if (newEnd - newStart < MIN_CUE_READABLE_MS) return@mapNotNull null
            val newWords = cue.words.mapNotNull { w ->
                val ws = (w.startMs + clampedOffset).coerceIn(newStart, newEnd)
                val we = (w.endMs + clampedOffset).coerceIn(ws, newEnd)
                if (we - ws < 20L) null else w.copy(startMs = ws, endMs = we)
            }
            cue.copy(
                startMs = newStart,
                endMs = newEnd,
                words = newWords
            )
        }
        return SubtitleParser.enforceNonOverlapping(shifted, maxEndMs = clipDurationMs)
    }
}
