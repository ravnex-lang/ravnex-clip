package com.ravnex.clip.social

import com.ravnex.clip.ai.ModelCatalog
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject

/**
 * Authorized post performance snapshot (§13).
 * STRICT HONESTY RULE: Unavailable metrics stay `null` and format as `"N/A"` — NEVER fabricated as `0`!
 */
data class PostMetricsSnapshot(
    val remotePostId: String,
    val platformId: String,
    val capturedAtMs: Long = System.currentTimeMillis(),
    val windowLabel: String = "24h",
    val views: Long? = null,
    val likes: Long? = null,
    val comments: Long? = null,
    val shares: Long? = null,
    val saves: Long? = null,
    val avgWatchSec: Float? = null,
    val completionRate: Float? = null,
    val sourceNoteTr: String = "Resmi YouTube Data API v3"
) {
    fun formatNullableLong(v: Long?): String = v?.toString() ?: "N/A"
    fun formatNullableFloat(v: Float?, suffix: String = ""): String = if (v == null) "N/A" else "${"%.1f".format(v)}$suffix"

    fun toJson(): JSONObject = JSONObject().apply {
        put("remotePostId", remotePostId)
        put("platformId", platformId)
        put("capturedAtMs", capturedAtMs)
        put("windowLabel", windowLabel)
        views?.let { put("views", it) }
        likes?.let { put("likes", it) }
        comments?.let { put("comments", it) }
        shares?.let { put("shares", it) }
        saves?.let { put("saves", it) }
        avgWatchSec?.let { put("avgWatchSec", it.toDouble()) }
        completionRate?.let { put("completionRate", it.toDouble()) }
        put("sourceNoteTr", sourceNoteTr)
    }

    companion object {
        fun fromJson(o: JSONObject): PostMetricsSnapshot = PostMetricsSnapshot(
            remotePostId = o.optString("remotePostId", ""),
            platformId = o.optString("platformId", "youtube_shorts"),
            capturedAtMs = o.optLong("capturedAtMs", 0L),
            windowLabel = o.optString("windowLabel", "24h"),
            views = if (o.has("views") && !o.isNull("views")) o.optLong("views") else null,
            likes = if (o.has("likes") && !o.isNull("likes")) o.optLong("likes") else null,
            comments = if (o.has("comments") && !o.isNull("comments")) o.optLong("comments") else null,
            shares = if (o.has("shares") && !o.isNull("shares")) o.optLong("shares") else null,
            saves = if (o.has("saves") && !o.isNull("saves")) o.optLong("saves") else null,
            avgWatchSec = if (o.has("avgWatchSec") && !o.isNull("avgWatchSec")) o.optDouble("avgWatchSec").toFloat() else null,
            completionRate = if (o.has("completionRate") && !o.isNull("completionRate")) o.optDouble("completionRate").toFloat() else null,
            sourceNoteTr = o.optString("sourceNoteTr", "Resmi API")
        )
    }
}

data class AnalyticsFetchResult(
    val ok: Boolean,
    val snapshot: PostMetricsSnapshot? = null,
    val httpCode: Int = 0,
    val messageTr: String
)

/**
 * Official YouTube Data API v3 video statistics read adapter (§13).
 * Injectable [baseUrl] for deterministic MockWebServer verification; NEVER scrapes or fabricates metrics!
 */
class YouTubeAnalyticsAdapter(
    private val http: OkHttpClient = ModelCatalog.defaultClient(),
    private val baseUrl: String = "https://www.googleapis.com/youtube/v3"
) {
    fun fetchVideoStatistics(
        videoId: String,
        accessToken: String,
        windowLabel: String = "24h"
    ): AnalyticsFetchResult {
        val cleanId = videoId.trim()
        if (cleanId.isBlank() || accessToken.isBlank()) {
            return AnalyticsFetchResult(false, messageTr = "Video kimliği veya yetkili YouTube belirteci eksik.")
        }
        val url = "$baseUrl/videos".toHttpUrlOrNull()?.newBuilder()
            ?.addQueryParameter("part", "statistics")
            ?.addQueryParameter("id", cleanId)
            ?.build()
            ?: return AnalyticsFetchResult(false, messageTr = "Geçersiz YouTube API adresi.")

        return try {
            val req = Request.Builder()
                .url(url)
                .header("Authorization", "Bearer ${accessToken.trim()}")
                .get()
                .build()
            http.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    return AnalyticsFetchResult(false, httpCode = resp.code, messageTr = "YouTube istatistikleri alınamadı (HTTP ${resp.code}).")
                }
                val root = JSONObject(resp.body?.string().orEmpty())
                val items = root.optJSONArray("items")
                val stats = items?.optJSONObject(0)?.optJSONObject("statistics")
                    ?: return AnalyticsFetchResult(false, httpCode = resp.code, messageTr = "YouTube video istatistiği bulunamadı (özel veya silinmiş olabilir).")

                // Unavailable fields remain strictly null (rendered as N/A, NEVER 0!)
                val views = stats.optString("viewCount", "").toLongOrNull()
                val likes = stats.optString("likeCount", "").toLongOrNull()
                val comments = stats.optString("commentCount", "").toLongOrNull()
                val snapshot = PostMetricsSnapshot(
                    remotePostId = cleanId,
                    platformId = "youtube_shorts",
                    windowLabel = windowLabel,
                    views = views,
                    likes = likes,
                    comments = comments,
                    shares = null, // Not exposed by Data API v3 videos.list -> strictly N/A
                    saves = null,
                    avgWatchSec = null, // Requires YouTube Analytics API yt-analytics.readonly -> strictly N/A here
                    completionRate = null,
                    sourceNoteTr = "Resmi YouTube Data API v3 (videos.list · ek metrikler Analytics API gerektirir)"
                )
                AnalyticsFetchResult(true, snapshot = snapshot, httpCode = resp.code, messageTr = "YouTube metrikleri güncellendi ✓")
            }
        } catch (e: Exception) {
            AnalyticsFetchResult(false, messageTr = "YouTube analitik ağ hatası: ${e.message ?: e.javaClass.simpleName}")
        }
    }
}
