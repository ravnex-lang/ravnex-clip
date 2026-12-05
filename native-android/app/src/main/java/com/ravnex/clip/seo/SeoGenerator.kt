package com.ravnex.clip.seo

import com.ravnex.clip.ai.AIOrchestrator
import com.ravnex.clip.ai.Task
import com.ravnex.clip.model.ClipCandidate
import com.ravnex.clip.model.LanguageOption
import com.ravnex.clip.model.SeoPackage
import com.ravnex.clip.model.TargetPlatform
import com.ravnex.clip.subtitle.SubtitleParser
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

/**
 * Generates platform-specific SEO & publishing kits for every clip (Section 9, V4.8 Bilingual & Non-Duplicate):
 *  - Primary title + 3 alternatives (grounded in actual clip speech, zero misleading clickbait)
 *  - Selectable Turkish or English output language (`seoLanguage`)
 *  - Batch deduplication (`ensureUniqueBatchTitles`) guaranteeing Clip 1/2/3 never share identical titles
 *  - Platform description, SEO keywords, relevant hashtags, YouTube tags
 *  - Short cover/thumbnail headline, summary, target audience, 3-second hook suggestion
 *  - Clearly labeled estimated retention potential (NEVER fabricated trend/view guarantees!)
 */
object SeoGenerator {

    fun generateBatch(
        clips: List<ClipCandidate>,
        platform: TargetPlatform,
        orchestrator: AIOrchestrator?,
        seoLanguage: LanguageOption = LanguageOption.TURKISH
    ): Map<String, SeoPackage> {
        if (clips.isEmpty()) return emptyMap()
        val effectiveLang = if (seoLanguage == LanguageOption.ENGLISH) LanguageOption.ENGLISH else LanguageOption.TURKISH
        val rawMap = if (orchestrator != null && orchestrator.hasAnyProviderFor(Task.SEO)) {
            val aiMap = runCatching { generateWithAi(clips, platform, orchestrator, effectiveLang) }.getOrNull()
            if (!aiMap.isNullOrEmpty()) {
                clips.associate { c -> c.id to (aiMap[c.id] ?: buildLocalFallback(c, platform, effectiveLang)) }
            } else {
                clips.associate { c -> c.id to buildLocalFallback(c, platform, effectiveLang) }
            }
        } else {
            clips.associate { c -> c.id to buildLocalFallback(c, platform, effectiveLang) }
        }
        return ensureUniqueBatchTitles(rawMap, clips, platform, effectiveLang)
    }

    /**
     * V4.8 Pure-Kotlin Batch Title & Cover Deduplicator:
     * Ensures that multiple clips from the same source video NEVER receive identical `primaryTitle` or
     * identical `coverHeadline` — differentiates duplicates using each clip's actual distinct text/part label
     * while staying strictly grounded in real clip content (zero invented claims!).
     */
    fun ensureUniqueBatchTitles(
        seoMap: Map<String, SeoPackage>,
        clips: List<ClipCandidate>,
        platform: TargetPlatform,
        seoLanguage: LanguageOption = LanguageOption.TURKISH
    ): Map<String, SeoPackage> {
        if (seoMap.size <= 1) return seoMap
        val isEn = seoLanguage == LanguageOption.ENGLISH
        val locale = if (isEn) Locale.US else Locale.forLanguageTag("tr-TR")
        val usedTitles = HashSet<String>()
        val usedCovers = HashSet<String>()
        val result = LinkedHashMap<String, SeoPackage>(seoMap.size)

        for ((orderIdx, clip) in clips.withIndex()) {
            val pkg = seoMap[clip.id] ?: continue
            var title = pkg.primaryTitle.trim()
            val normTitle = title.lowercase(locale)
            if (normTitle in usedTitles) {
                // Try picking a non-duplicate alternative or distinct sentence from this clip's own subtitles
                val altCandidate = pkg.alternativeTitles.firstOrNull { alt ->
                    val clean = alt.trim()
                    clean.length >= 6 && clean.lowercase(locale) !in usedTitles
                }
                val distinctSentence = clip.subtitles
                    .map { it.text.trim() }
                    .firstOrNull { line -> line.length >= 10 && line.lowercase(locale) !in usedTitles }
                val suffixTag = clip.resolvedPartLabel ?: if (isEn) "Clip ${orderIdx + 1}" else "Bölüm ${orderIdx + 1}"
                title = when {
                    altCandidate != null -> altCandidate.take(platform.maxTitleChars)
                    distinctSentence != null -> distinctSentence.take(platform.maxTitleChars)
                    else -> {
                        val suffix = " — $suffixTag"
                        (title.take((platform.maxTitleChars - suffix.length).coerceAtLeast(12)) + suffix)
                            .take(platform.maxTitleChars)
                    }
                }
            }
            usedTitles += title.lowercase(locale)

            var cover = pkg.coverHeadline.trim()
            if (cover.lowercase(locale) in usedCovers) {
                val suffixTag = clip.resolvedPartLabel ?: if (isEn) "#${orderIdx + 1}" else "BÖLÜM ${orderIdx + 1}"
                val candidateFromTitle = title.split(Regex("\\s+")).take(4).joinToString(" ").uppercase(locale)
                cover = if (candidateFromTitle.lowercase(locale) !in usedCovers) {
                    candidateFromTitle.take(36)
                } else {
                    ("${cover.take(26)} $suffixTag").trim().take(36)
                }
            }
            usedCovers += cover.lowercase(locale)

            result[clip.id] = if (title == pkg.primaryTitle && cover == pkg.coverHeadline) {
                pkg
            } else {
                pkg.copy(primaryTitle = title, coverHeadline = cover)
            }
        }
        // Preserve any extra entries not matched in clips list
        for ((k, v) in seoMap) {
            if (k !in result) result[k] = v
        }
        return result
    }

    private fun generateWithAi(
        clips: List<ClipCandidate>,
        platform: TargetPlatform,
        orchestrator: AIOrchestrator,
        seoLanguage: LanguageOption
    ): Map<String, SeoPackage> {
        val isEn = seoLanguage == LanguageOption.ENGLISH
        val inputArr = JSONArray()
        clips.forEach { c ->
            val speech = c.subtitles.joinToString(" ") {
                if (isEn && !it.translatedText.isNullOrBlank()) it.translatedText else it.text
            }.take(900)
            inputArr.put(JSONObject()
                .put("id", c.id)
                .put("title", c.title)
                .put("durationSec", (c.durationMs / 1000.0))
                .put("reason", c.reason)
                .put("transcript", speech.ifBlank {
                    if (isEn) "(No subtitle text — source: ${c.sourceDisplayName})"
                    else "(Altyazı metni yok — kaynak: ${c.sourceDisplayName})"
                }))
        }
        val prompt = if (isEn) {
            """
            You are an honest ${platform.shortLabel} content strategist and English SEO specialist.
            For each clip below, create a publishing kit strictly grounded in the clip's REAL transcript/content.
            Rules:
            - NEVER invent events not present in the transcript, NEVER write misleading clickbait or fake view/trend guarantees.
            - Every clip in the batch MUST have a DISTINCT primaryTitle and coverHeadline (zero duplicates).
            - primaryTitle max ${platform.maxTitleChars} characters.
            - End "retentionEstimate" with "(estimated — not real platform trend data)".
            - Return ONLY a valid JSON array:
            [{
              "id": "<clip id>",
              "primaryTitle": "Primary title",
              "alternativeTitles": ["Alternative 1", "Alternative 2", "Alternative 3"],
              "description": "Concise natural description",
              "keywords": ["keyword1", "keyword2", "keyword3"],
              "hashtags": ["#tag1", "#tag2", "#tag3"],
              "youtubeTags": ["tag1", "tag2", "tag3"],
              "coverHeadline": "2-4 WORD COVER",
              "summary": "1-2 sentence summary",
              "targetAudience": "Target audience",
              "hookSuggestion": "First 3s hook suggestion",
              "retentionEstimate": "Medium-High (estimated — not real platform trend data)"
            }]

            Clips:
            $inputArr
            """.trimIndent()
        } else {
            """
            Sen dürüst bir ${platform.labelTr} içerik stratejisti ve Türkçe SEO uzmanısın.
            Aşağıdaki her klip için YALNIZCA videonun gerçek içeriğine dayanan yayın paketi oluştur.
            Kurallar:
            - Yanıltıcı/abartılı clickbait, alakasız hashtag ve sahte izlenme/trend garantisi KESİNLİKLE yazma.
            - Toplu üretimde her klibin primaryTitle ve coverHeadline değeri BİRBİRİNDEN FARKLI olsun (tekrar başlık yazma).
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
        }

        val res = orchestrator.complete(Task.SEO, prompt)
        return parseSeoBatchJson(res.text, clips, platform, "AI: ${res.provider.displayName} · ${res.model}", seoLanguage)
    }

    fun parseSeoBatchJson(
        rawText: String,
        clips: List<ClipCandidate>,
        platform: TargetPlatform,
        sourceLabel: String,
        seoLanguage: LanguageOption = LanguageOption.TURKISH
    ): Map<String, SeoPackage> {
        val isEn = seoLanguage == LanguageOption.ENGLISH
        val jsonStr = SubtitleParser.extractJsonArray(rawText) ?: return emptyMap()
        val arr = runCatching { JSONArray(jsonStr) }.getOrNull() ?: return emptyMap()
        val out = mutableMapOf<String, SeoPackage>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val id = o.optString("id", "").ifBlank { clips.getOrNull(i)?.id.orEmpty() }
            if (id.isBlank()) continue
            val fallback = clips.firstOrNull { it.id == id }?.let { buildLocalFallback(it, platform, seoLanguage) }

            val primaryTitle = o.optString("primaryTitle", "").trim()
                .ifEmpty { fallback?.primaryTitle ?: if (isEn) "Short Clip" else "Kısa Klip" }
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
            val audience = o.optString("targetAudience", "").trim().ifEmpty {
                if (isEn) "Short-form vertical video viewers" else "Kısa dikey video izleyicileri"
            }
            val hook = o.optString("hookSuggestion", "").trim().ifEmpty { fallback?.hookSuggestion.orEmpty() }
            val rawRet = o.optString("retentionEstimate", "").trim().ifEmpty {
                if (isEn) "Estimated (not real platform trend data)" else "Tahmini (gerçek trend verisi değil)"
            }
            val ret = if (isEn) {
                if ("estimated" in rawRet.lowercase(Locale.US)) rawRet else "$rawRet (estimated — not real platform trend data)"
            } else {
                if ("tahmini" in rawRet.lowercase(Locale.forLanguageTag("tr-TR"))) rawRet else "$rawRet (tahmini — gerçek trend verisi değil)"
            }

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
        return ensureUniqueBatchTitles(out, clips, platform, seoLanguage)
    }

    /** Honest deterministic local SEO kit built solely from actual clip title/subtitles (zero invented claims). */
    fun buildLocalFallback(
        clip: ClipCandidate,
        platform: TargetPlatform,
        seoLanguage: LanguageOption = LanguageOption.TURKISH
    ): SeoPackage {
        val isEn = seoLanguage == LanguageOption.ENGLISH
        val locale = if (isEn) Locale.US else Locale.forLanguageTag("tr-TR")
        val text = clip.subtitles.joinToString(" ") { cue ->
            if (isEn && !cue.translatedText.isNullOrBlank()) cue.translatedText else cue.text
        }.trim()
        val firstSentence = text.split(Regex("[.!?]")).firstOrNull { it.trim().length > 8 }?.trim()
        val baseTitle = (firstSentence ?: clip.title).take(platform.maxTitleChars)

        val stopWords = setOf(
            "ve", "ile", "bir", "bu", "şu", "için", "ama", "fakat", "daha", "çok", "gibi", "olan",
            "olarak", "kadar", "nasıl", "neden", "the", "and", "for", "that", "this", "with", "from",
            "have", "will", "your", "about", "what", "when", "they", "been", "into"
        )
        val tokens = (text.ifBlank { clip.title })
            .lowercase(locale)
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
        val coverWords = baseTitle.split(Regex("\\s+")).take(4).joinToString(" ").uppercase(locale)

        val retentionTier = if (isEn) {
            when {
                clip.score >= 82f -> "High potential (estimated — local score ${clip.score.toInt()}%, not real platform trend data)"
                clip.score >= 65f -> "Medium-High potential (estimated — local score ${clip.score.toInt()}%, not real platform trend data)"
                else -> "Medium potential (estimated — local score ${clip.score.toInt()}%, not real platform trend data)"
            }
        } else {
            when {
                clip.score >= 82f -> "Yüksek potansiyel (tahmini — yerel skor %${clip.score.toInt()}, gerçek trend verisi değil)"
                clip.score >= 65f -> "Orta-Yüksek potansiyel (tahmini — yerel skor %${clip.score.toInt()}, gerçek trend verisi değil)"
                else -> "Orta potansiyel (tahmini — yerel skor %${clip.score.toInt()}, gerçek trend verisi değil)"
            }
        }

        val summary = if (text.isNotBlank()) text.take(180) + if (text.length > 180) "…" else ""
        else if (isEn) "${clip.title} (${"%.1f".format(clip.durationMs / 1000.0)}s · ${clip.reason})"
        else "${clip.title} (${"%.1f".format(clip.durationMs / 1000.0)} sn · ${clip.reason})"

        val description = buildString {
            append(summary)
            append("\n\n")
            append(hashtags.joinToString(" "))
        }

        val formatDesc = if (isEn) {
            if (clip.aspectRatio.ratioW > clip.aspectRatio.ratioH) "landscape video" else "short-form video"
        } else {
            if (clip.aspectRatio.ratioW > clip.aspectRatio.ratioH) "yatay video" else "kısa video"
        }
        return SeoPackage(
            platform = platform,
            primaryTitle = baseTitle,
            alternativeTitles = if (isEn) listOf(
                "$baseTitle | Key Moment".take(platform.maxTitleChars),
                "Quick Take: $baseTitle".take(platform.maxTitleChars),
                "${clip.title} (${(clip.durationMs / 1000L)}s)".take(platform.maxTitleChars)
            ) else listOf(
                "$baseTitle | Öne Çıkan An".take(platform.maxTitleChars),
                "Kısa Özet: $baseTitle".take(platform.maxTitleChars),
                "${clip.title} (${(clip.durationMs / 1000L)} sn)".take(platform.maxTitleChars)
            ),
            description = description,
            keywords = tokens.ifEmpty {
                if (isEn) listOf("short video", platform.shortLabel.lowercase(Locale.US))
                else listOf("kısa video", platform.shortLabel.lowercase(locale))
            },
            hashtags = hashtags,
            youtubeTags = (tokens + listOf(platform.shortLabel.lowercase(locale), formatDesc)).distinct(),
            coverHeadline = coverWords.ifBlank { clip.title.take(24).uppercase(locale) },
            summary = summary,
            targetAudience = if (isEn) "${platform.shortLabel} $formatDesc viewers" else "${platform.labelTr} $formatDesc izleyicileri",
            hookSuggestion = if (isEn) {
                if (firstSentence != null) "Open cleanly in the first 2 seconds with '$coverWords' on screen."
                else "Open the first 2 seconds with clear framing and a concise headline."
            } else {
                if (firstSentence != null) "İlk 2 saniyede ekranda '$coverWords' vurgusu ile doğrudan konuşmaya girin."
                else "İlk 2 saniyede güçlü bir başlık metni ve net kadrajla izleyiciyi yakalayın."
            },
            estimatedRetentionLabel = retentionTier,
            generatedBy = if (isEn) "Local Content Analysis (Non-AI)" else "Yerel İçerik Analizi (AI Değil)"
        )
    }

    private fun jsonStringList(arr: JSONArray?): List<String> {
        if (arr == null) return emptyList()
        return (0 until arr.length()).mapNotNull { arr.optString(it, "").trim().takeIf { s -> s.isNotEmpty() } }
    }
}
