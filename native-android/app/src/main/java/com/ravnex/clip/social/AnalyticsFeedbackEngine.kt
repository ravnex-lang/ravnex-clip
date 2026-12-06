package com.ravnex.clip.social

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

data class PostPerformanceRecord(
    val recordId: String,
    val clipId: String,
    val remotePostId: String,
    val platformId: String,
    val durationSec: Int,
    val subtitleModeId: String = "word_highlight",
    val coverTemplateId: String = "clean_premium",
    val snapshots: List<PostMetricsSnapshot> = emptyList()
) {
    val latestViews: Long? get() = snapshots.maxByOrNull { it.capturedAtMs }?.views

    fun toJson(): JSONObject = JSONObject().apply {
        put("recordId", recordId)
        put("clipId", clipId)
        put("remotePostId", remotePostId)
        put("platformId", platformId)
        put("durationSec", durationSec)
        put("subtitleModeId", subtitleModeId)
        put("coverTemplateId", coverTemplateId)
        put("snapshots", JSONArray().apply { snapshots.forEach { put(it.toJson()) } })
    }

    companion object {
        fun fromJson(o: JSONObject): PostPerformanceRecord {
            val snapArr = o.optJSONArray("snapshots")
            val snaps = mutableListOf<PostMetricsSnapshot>()
            if (snapArr != null) {
                for (i in 0 until snapArr.length()) {
                    snapArr.optJSONObject(i)?.let { snaps += PostMetricsSnapshot.fromJson(it) }
                }
            }
            return PostPerformanceRecord(
                recordId = o.optString("recordId", ""),
                clipId = o.optString("clipId", ""),
                remotePostId = o.optString("remotePostId", ""),
                platformId = o.optString("platformId", "youtube_shorts"),
                durationSec = o.optInt("durationSec", 30),
                subtitleModeId = o.optString("subtitleModeId", "word_highlight"),
                coverTemplateId = o.optString("coverTemplateId", "clean_premium"),
                snapshots = snaps
            )
        }
    }
}

data class FeedbackReport(
    val hasEnoughData: Boolean,
    val sampleCount: Int,
    val minRequiredSamples: Int = AnalyticsFeedbackEngine.MIN_SAMPLES_FOR_LEARNING,
    val summaryTr: String,
    val manualPreferenceHints: List<String> = emptyList()
)

/**
 * Honest Post-Publish Performance Evaluation & Manual-Approval Feedback Engine (§13).
 *  - Below [MIN_SAMPLES_FOR_LEARNING] (5 real published posts with authorized metrics), ALWAYS reports
 *    "Öğrenme için veri yetersiz" and NEVER invents trends or growth guarantees!
 *  - Above threshold, produces transparent descriptive preference hints that require explicit user approval.
 */
object AnalyticsFeedbackEngine {

    const val MIN_SAMPLES_FOR_LEARNING = 5
    private const val FILE_NAME = "ravnex_analytics_v1.json"

    fun evaluate(records: List<PostPerformanceRecord>): FeedbackReport {
        val valid = records.filter { it.latestViews != null }
        if (valid.size < MIN_SAMPLES_FOR_LEARNING) {
            return FeedbackReport(
                hasEnoughData = false,
                sampleCount = valid.size,
                summaryTr = "Öğrenme için veri yetersiz (${valid.size}/$MIN_SAMPLES_FOR_LEARNING doğrulanmış yayın metriği mevcut). En az $MIN_SAMPLES_FOR_LEARNING gerçek gönderi ölçülmeden otomatik öneri üretilmez.",
                manualPreferenceHints = emptyList()
            )
        }

        val hints = mutableListOf<String>()
        val byDurBucket = valid.groupBy { rec ->
            when {
                rec.durationSec < 25 -> "15–24 sn"
                rec.durationSec <= 45 -> "25–45 sn"
                else -> "46+ sn"
            }
        }
        val bestDur = byDurBucket.entries.maxByOrNull { (_, list) -> list.mapNotNull { it.latestViews }.average() }
        if (bestDur != null) {
            val avg = bestDur.value.mapNotNull { it.latestViews }.average().toLong()
            hints += "Süre gözlemi (${bestDur.value.size} klip): '$bestDur' aralığı ortalama $avg görüntülenme aldı (garanti değildir, manuel tercih olarak uygulanabilir)."
        }

        val byCover = valid.groupBy { it.coverTemplateId }
        val bestCover = byCover.entries.maxByOrNull { (_, list) -> list.mapNotNull { it.latestViews }.average() }
        if (bestCover != null && byCover.size >= 2) {
            val avg = bestCover.value.mapNotNull { it.latestViews }.average().toLong()
            hints += "Kapak şablonu gözlemi: '${bestCover.key}' şablonu bu örneklemde ortalama $avg görüntülenme ile önde."
        }

        return FeedbackReport(
            hasEnoughData = true,
            sampleCount = valid.size,
            summaryTr = "${valid.size} yetkili gönderi verisi özetlendi. Öneriler geçmiş veriye dayalı betimsel ipuçlarıdır; kesin izlenme/viral garantisi vermez ve manuel onay olmadan ayar değiştirmez.",
            manualPreferenceHints = hints
        )
    }

    fun loadAll(context: Context): List<PostPerformanceRecord> {
        val f = File(context.filesDir, FILE_NAME)
        if (!f.isFile) return emptyList()
        return runCatching {
            val arr = JSONObject(f.readText(Charsets.UTF_8)).optJSONArray("records") ?: return emptyList()
            (0 until arr.length()).mapNotNull { arr.optJSONObject(it)?.let(PostPerformanceRecord::fromJson) }
        }.getOrDefault(emptyList())
    }

    fun saveAll(context: Context, records: List<PostPerformanceRecord>) {
        val f = File(context.filesDir, FILE_NAME)
        runCatching {
            val obj = JSONObject().put("schemaVersion", 1).put("records", JSONArray().apply { records.forEach { put(it.toJson()) } })
            f.writeText(obj.toString(2), Charsets.UTF_8)
        }
    }
}
