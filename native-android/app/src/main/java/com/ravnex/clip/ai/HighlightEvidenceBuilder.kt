package com.ravnex.clip.ai

import com.ravnex.clip.ml.OcrTimelineEvent
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

/**
 * V4.5+ pure (Android-free, JVM-testable) evidence builder for multimodal clip-selection verification:
 * every candidate gets an explicit id, absolute [startSec..endSec], OCR screen events inside its window,
 * and a motion summary relative to the whole source — so the second-pass model judges real evidence
 * instead of a single anonymous thumbnail.
 */
object HighlightEvidenceBuilder {

    /** Hook / mid / payoff sample times strictly inside the candidate window. */
    fun stripSampleTimesMs(startMs: Long, endMs: Long): List<Long> {
        if (endMs <= startMs) return listOf(startMs)
        val len = endMs - startMs
        val hook = startMs + minOf(1_500L, (len * 0.15).toLong())
        val mid = startMs + len / 2
        val payoff = endMs - minOf(1_500L, (len * 0.10).toLong())
        return listOf(hook, mid, payoff).map { it.coerceIn(startMs, endMs) }.distinct()
    }

    fun buildCandidateEvidenceJson(
        candidates: List<AiHighlightProposal>,
        ocrEvents: List<OcrTimelineEvent>,
        motionScoresByMs: List<Pair<Long, Float>>
    ): JSONArray {
        val arr = JSONArray()
        val sortedMotion = motionScoresByMs.map { it.second }.sorted()
        val median = if (sortedMotion.isEmpty()) 0f else sortedMotion[sortedMotion.size / 2]
        candidates.forEachIndexed { idx, c ->
            val o = JSONObject()
                .put("id", idx + 1)
                .put("title", c.title)
                .put("startSec", round1(c.startMs / 1000.0))
                .put("endSec", round1(c.endMs / 1000.0))
                .put("score", c.score.toInt())
                .put("reason", c.reason)
            val evs = ocrEvents.filter { it.ptsUs / 1000L in c.startMs..c.endMs }.sortedBy { it.ptsUs }.take(6)
            if (evs.isNotEmpty()) {
                val ea = JSONArray()
                evs.forEach { e ->
                    ea.put(JSONObject()
                        .put("tSec", round1(e.ptsUs / 1_000_000.0))
                        .put("type", e.eventType)
                        .put("label", e.label.take(40)))
                }
                o.put("screenEvents", ea)
            }
            val inside = motionScoresByMs.filter { it.first in c.startMs..c.endMs }.map { it.second }
            if (inside.isNotEmpty()) {
                val peak = inside.maxOrNull() ?: 0f
                val level = when {
                    peak >= median * 2.2f && peak >= 0.08f -> "yüksek"
                    peak >= median * 1.3f -> "orta"
                    else -> "düşük"
                }
                o.put("motion", level)
            }
            arr.put(o)
        }
        return arr
    }

    fun buildVerificationPrompt(
        contentTypeLabel: String,
        requestedCount: Int,
        minSec: Int,
        maxSec: Int,
        candidatesJson: String,
        visualNote: String
    ): String = buildString {
        appendLine("Aşağıda $contentTypeLabel türünde bir videonun tamamından çıkarılmış aday klipler var (her adayın id'si, kaynak videodaki mutlak [startSec–endSec] aralığı, varsa ekran olayları (OCR) ve hareket seviyesi verildi).")
        appendLine("Görevin: Tek başına anlam bütünlüğü zayıf, cümle ortasında kesilen veya birbirini tekrarlayan adayları ele; en güçlü kanca + gelişme + kapanışa sahip, çakışmayan en iyi $requestedCount klibi seç ve sırala.")
        appendLine("Konuşma olmasa bile güçlü ekran olayı (zafer, eleme, skor değişimi, slayt geçişi) veya yüksek görsel aksiyon içeren adaylar değerlidir.")
        if (visualNote.isNotBlank()) appendLine(visualNote)
        appendLine("Her klip KESİNLİKLE $minSec–$maxSec sn aralığında ve içeriğe göre farklı sürelerde olmalıdır.")
        appendLine("YALNIZCA geçerli JSON dizisi döndür:")
        appendLine("[{\"id\":1,\"title\":\"...\",\"startSec\":...,\"endSec\":...,\"score\":94,\"hookType\":\"...\",\"reason\":\"...\"}]")
        appendLine()
        appendLine("Adaylar:")
        append(candidatesJson)
    }

    private fun round1(v: Double): Double = String.format(Locale.US, "%.1f", v).toDouble()
}
