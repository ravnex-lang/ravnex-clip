package com.ravnex.clip.seo

import com.ravnex.clip.ai.AIOrchestrator
import com.ravnex.clip.ai.Task
import com.ravnex.clip.model.ClipCandidate
import com.ravnex.clip.model.SeoPackage
import com.ravnex.clip.model.TargetPlatform
import com.ravnex.clip.subtitle.SubtitleParser
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

/**
 * Generates platform-specific SEO & publishing kits for every clip (Section 9):
 *  - Primary title + 3 alternatives (grounded in actual clip speech, zero misleading clickbait)
 *  - Platform description, SEO keywords, relevant hashtags, YouTube tags
 *  - Short cover/thumbnail headline, summary, target audience, 3-second hook suggestion
 *  - Clearly labeled estimated retention potential (NEVER fabricated trend/view guarantees!)
 * Uses at most 1 compact batch AI call for all clips together to conserve free quota,
 * with a clean offline deterministic fallback when no AI is connected.
 */
object SeoGenerator {

    fun generateBatch(
        clips: List<ClipCandidate>,
        platform: TargetPlatform,
        orchestrator: AIOrchestrator?
    ): Map<String, SeoPackage> {
        if (clips.isEmpty()) return emptyMap()
        if (orchestrator != null && orchestrator.hasAnyProviderFor(Task.SEO)) {
            val aiMap = runCatching { generateWithAi(clips, platform, orchestrator) }.getOrNull()
            if (!aiMap.isNullOrEmpty()) {
                return clips.associate { c -> c.id to (aiMap[c.id] ?: buildLocalFallback(c, platform)) }
            }
        }
        return clips.associate { c -> c.id to buildLocalFallback(c, platform) }
    }

    private fun generateWithAi(
        clips: List<ClipCandidate>,
        platform: TargetPlatform,
        orchestrator: AIOrchestrator
    ): Map<String, SeoPackage> {
        val inputArr = JSONArray()
        clips.forEach { c ->
            val speech = c.subtitles.joinToString(" ") { it.text }.take(900)
            inputArr.put(JSONObject()
                .put("id", c.id)
                .put("title", c.title)
                .put("durationSec", (c.durationMs / 1000.0))
                .put("reason", c.reason)
                .put("transcript", speech.ifBlank { "(Altyazı metni yok — kaynak: ${c.sourceDisplayName})" }))
        }
        val prompt = """
            Sen dürüst bir ${platform.labelTr} içerik stratejisti ve Türkçe SEO uzmanısın.
            Aşağıdaki her klip için YALNIZCA videonun gerçek içeriğine dayanan yayın paketi oluştur.
            Kurallar:
            - Yanıltıcı/abartılı clickbait, alakasız hashtag ve sahte izlenme/trend garantisi KESİNLİKLE yazma.
            - Başlık en fazla ${platform.maxTitleChars} karakter olsun.
            - "retentionEstimate" değerinin sonuna "(tahmini — gerçek trend verisi değil)" ibaresini ekle.
            - YALNIZCA geçerli JSON dizisi döndür:
            [{
              "id": "<klip id>",
              "primaryTitle": "Ana başlık",
              "alternativeTitles": ["Alternatif 1", "Alternatif 2", "Alternatif 3"],
              "description": "Kısa, doğal açıklama",
              "keywords": ["anahtar1", "anahtar2", "anahtar3"],
              "hashtags": ["#etiket1", "#etiket2", "#etiket3"],
              "youtubeTags": ["etiket1", "etiket2", "etiket3"],
              "coverHeadline": "2-4 KELİME KAPAK",
              "summary": "1-2 cümle özet",
              "targetAudience": "Hedef kitle",
              "hookSuggestion": "İlk 3 sn kanca önerisi",
              "retentionEstimate": "Orta-Yüksek (tahmini — gerçek trend verisi değil)"
            }]

            Klipler:
            $inputArr
        """.trimIndent()

        val res = orchestrator.complete(Task.SEO, prompt)
        return parseSeoBatchJson(res.text, clips, platform, "AI: ${res.provider.displayName} · ${res.model}")
    }

    fun parseSeoBatchJson(
        rawText: String,
        clips: List<ClipCandidate>,
        platform: TargetPlatform,
        sourceLabel: String
    ): Map<String, SeoPackage> {
        val jsonStr = SubtitleParser.extractJsonArray(rawText) ?: return emptyMap()
        val arr = runCatching { JSONArray(jsonStr) }.getOrNull() ?: return emptyMap()
        val out = mutableMapOf<String, SeoPackage>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val id = o.optString("id", "").ifBlank { clips.getOrNull(i)?.id.orEmpty() }
            if (id.isBlank()) continue
            val fallback = clips.firstOrNull { it.id == id }?.let { buildLocalFallback(it, platform) }

            val primaryTitle = o.optString("primaryTitle", "").trim()
                .ifEmpty { fallback?.primaryTitle ?: "Kısa Klip" }
                .take(platform.maxTitleChars)
            val alts = jsonStringList(o.optJSONArray("alternativeTitles")).ifEmpty { fallback?.alternativeTitles.orEmpty() }
            val desc = o.optString("description", "").trim().ifEmpty { fallback?.description.orEmpty() }
            val keywords = jsonStringList(o.optJSONArray("keywords")).ifEmpty { fallback?.keywords.orEmpty() }
            val hashtags = jsonStringList(o.optJSONArray("hashtags"))
                .map { if (it.startsWith("#")) it else "#$it" }
                .ifEmpty { fallback?.hashtags.orEmpty() }
            val ytTags = jsonStringList(o.optJSONArray("youtubeTags")).ifEmpty { keywords }
            val cover = o.optString("coverHeadline", "").trim().ifEmpty { fallback?.coverHeadline ?: primaryTitle.take(24) }
            val summary = o.optString("summary", "").trim().ifEmpty { fallback?.summary.orEmpty() }
            val audience = o.optString("targetAudience", "").trim().ifEmpty { "Kısa dikey video izleyicileri" }
            val hook = o.optString("hookSuggestion", "").trim().ifEmpty { fallback?.hookSuggestion.orEmpty() }
            val rawRet = o.optString("retentionEstimate", "").trim().ifEmpty { "Tahmini (gerçek trend verisi değil)" }
            val ret = if ("tahmini" in rawRet.lowercase(Locale("tr", "TR"))) rawRet else "$rawRet (tahmini — gerçek trend verisi değil)"

            out[id] = SeoPackage(
                platform = platform,
                primaryTitle = primaryTitle,
                alternativeTitles = alts.take(3),
                description = desc,
                keywords = keywords.take(8),
                hashtags = hashtags.take(8),
                youtubeTags = ytTags.take(12),
                coverHeadline = cover.take(36),
                summary = summary,
                targetAudience = audience,
                hookSuggestion = hook,
                estimatedRetentionLabel = ret,
                generatedBy = sourceLabel
            )
        }
        return out
    }

    /** Honest deterministic local SEO kit built solely from actual clip title/subtitles (zero invented claims). */
    fun buildLocalFallback(clip: ClipCandidate, platform: TargetPlatform): SeoPackage {
        val text = clip.subtitles.joinToString(" ") { it.text }.trim()
        val firstSentence = text.split(Regex("[.!?]")).firstOrNull { it.trim().length > 8 }?.trim()
        val baseTitle = (firstSentence ?: clip.title).take(platform.maxTitleChars)

        val stopWords = setOf(
            "ve", "ile", "bir", "bu", "şu", "için", "ama", "fakat", "daha", "çok", "gibi", "olan",
            "olarak", "kadar", "nasıl", "neden", "the", "and", "for", "that", "this", "with", "from"
        )
        val tokens = (text.ifBlank { clip.title })
            .lowercase(Locale("tr", "TR"))
            .replace(Regex("[^a-zçğıöşü0-9\\s]"), " ")
            .split(Regex("\\s+"))
            .filter { it.length >= 4 && it !in stopWords }
            .groupingBy { it }
            .eachCount()
            .entries
            .sortedByDescending { it.value }
            .map { it.key }
            .take(6)

        val platformTag = when (platform) {
            TargetPlatform.YOUTUBE_SHORTS -> "#Shorts"
            TargetPlatform.YOUTUBE_LANDSCAPE -> "#YouTube"
            TargetPlatform.TIKTOK -> "#TikTok"
            TargetPlatform.INSTAGRAM_REELS -> "#Reels"
            TargetPlatform.INSTAGRAM_FEED -> "#Instagram"
            TargetPlatform.FACEBOOK_REELS -> "#FacebookReels"
            TargetPlatform.X_VIDEO -> "#Video"
        }
        val hashtags = (listOf(platformTag) + tokens.take(5).map { "#$it" }).distinct()
        val coverWords = baseTitle.split(Regex("\\s+")).take(4).joinToString(" ").uppercase(Locale("tr", "TR"))

        val retentionTier = when {
            clip.score >= 82f -> "Yüksek potansiyel (tahmini — yerel skor %${clip.score.toInt()}, gerçek trend verisi değil)"
            clip.score >= 65f -> "Orta-Yüksek potansiyel (tahmini — yerel skor %${clip.score.toInt()}, gerçek trend verisi değil)"
            else -> "Orta potansiyel (tahmini — yerel skor %${clip.score.toInt()}, gerçek trend verisi değil)"
        }

        val summary = if (text.isNotBlank()) text.take(180) + if (text.length > 180) "…" else ""
        else "${clip.title} (${"%.1f".format(clip.durationMs / 1000.0)} sn · ${clip.reason})"

        val description = buildString {
            append(summary)
            append("\n\n")
            append(hashtags.joinToString(" "))
        }

        val formatDesc = if (clip.aspectRatio.ratioW > clip.aspectRatio.ratioH) "yatay video" else "kısa video"
        return SeoPackage(
            platform = platform,
            primaryTitle = baseTitle,
            alternativeTitles = listOf(
                "$baseTitle | Öne Çıkan An".take(platform.maxTitleChars),
                "Kısa Özet: $baseTitle".take(platform.maxTitleChars),
                "${clip.title} (${(clip.durationMs / 1000L)} sn)".take(platform.maxTitleChars)
            ),
            description = description,
            keywords = tokens.ifEmpty { listOf("kısa video", platform.shortLabel.lowercase(Locale("tr", "TR"))) },
            hashtags = hashtags,
            youtubeTags = (tokens + listOf(platform.shortLabel.lowercase(Locale("tr", "TR")), formatDesc)).distinct(),
            coverHeadline = coverWords.ifBlank { clip.title.take(24).uppercase(Locale("tr", "TR")) },
            summary = summary,
            targetAudience = "${platform.labelTr} $formatDesc izleyicileri",
            hookSuggestion = if (firstSentence != null) "İlk 2 saniyede ekranda '$coverWords' vurgusu ile doğrudan konuşmaya girin."
            else "İlk 2 saniyede güçlü bir başlık metni ve net kadrajla izleyiciyi yakalayın.",
            estimatedRetentionLabel = retentionTier,
            generatedBy = "Yerel İçerik Analizi (AI Değil)"
        )
    }

    private fun jsonStringList(arr: JSONArray?): List<String> {
        if (arr == null) return emptyList()
        return (0 until arr.length()).mapNotNull { arr.optString(it, "").trim().takeIf { s -> s.isNotEmpty() } }
    }
}
