package com.ravnex.clip.seo

import com.ravnex.clip.ai.AIOrchestrator
import com.ravnex.clip.ai.ModelCatalog
import com.ravnex.clip.ai.hub.PromptInjectionGuard
import com.ravnex.clip.brand.BrandProfile
import com.ravnex.clip.model.ClipCandidate
import com.ravnex.clip.model.LanguageOption
import com.ravnex.clip.model.SeoPackage
import com.ravnex.clip.model.TargetPlatform
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

data class SeoQcResult(
    val passed: Boolean,
    val score: Int,
    val issues: List<String>,
    val notes: List<String>
)

data class KeywordResearchResult(
    val usedLiveApi: Boolean,
    val query: String,
    val relatedTerms: List<String>,
    val noteTr: String
)

/**
 * Optional, quota-bounded, cached official YouTube Data API v3 keyword research adapter (§09).
 * NEVER runs without an authorized token/key, NEVER scrapes unofficial endpoints, and ALWAYS discloses honestly
 * ("Trend araştırması yapılmadı") when unavailable!
 */
class YouTubeKeywordResearchAdapter(
    private val http: OkHttpClient = ModelCatalog.defaultClient(),
    private val baseUrl: String = "https://www.googleapis.com/youtube/v3",
    private val clockMs: () -> Long = { System.currentTimeMillis() }
) {
    private data class CacheEntry(val expiresAtMs: Long, val result: KeywordResearchResult)
    private val cache = ConcurrentHashMap<String, CacheEntry>()

    companion object {
        private const val CACHE_TTL_MS = 15L * 60L * 1000L
    }

    fun searchRelatedKeywords(
        query: String,
        oauthAccessToken: String?,
        regionCode: String = "TR"
    ): KeywordResearchResult {
        val cleanQ = query.trim().take(80)
        if (cleanQ.isBlank()) {
            return KeywordResearchResult(false, "", emptyList(), "Trend araştırması yapılmadı (arama terimi boş).")
        }
        val token = oauthAccessToken?.trim().orEmpty()
        if (token.isBlank()) {
            return KeywordResearchResult(
                usedLiveApi = false,
                query = cleanQ,
                relatedTerms = emptyList(),
                noteTr = "Trend araştırması yapılmadı (yetkili YouTube API belirteci bağlı değil)."
            )
        }
        val cacheKey = "${cleanQ.lowercase(TurkishCasing.TR_LOCALE)}|$regionCode"
        val now = clockMs()
        cache[cacheKey]?.let { entry ->
            if (entry.expiresAtMs > now) return entry.result
        }

        val url = "$baseUrl/search".toHttpUrlOrNull()?.newBuilder()
            ?.addQueryParameter("part", "snippet")
            ?.addQueryParameter("type", "video")
            ?.addQueryParameter("maxResults", "5")
            ?.addQueryParameter("regionCode", regionCode)
            ?.addQueryParameter("q", cleanQ)
            ?.build()
            ?: return KeywordResearchResult(false, cleanQ, emptyList(), "Trend araştırması yapılmadı (geçersiz uç nokta).")

        return try {
            val req = Request.Builder()
                .url(url)
                .header("Authorization", "Bearer $token")
                .get()
                .build()
            http.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    return KeywordResearchResult(
                        usedLiveApi = false,
                        query = cleanQ,
                        relatedTerms = emptyList(),
                        noteTr = "Trend araştırması yapılmadı (YouTube API HTTP ${resp.code})."
                    )
                }
                val body = resp.body?.string().orEmpty()
                val root = JSONObject(body)
                val items = root.optJSONArray("items")
                val tokenCounts = LinkedHashMap<String, Int>()
                if (items != null) {
                    for (i in 0 until items.length()) {
                        val title = items.optJSONObject(i)?.optJSONObject("snippet")?.optString("title", "").orEmpty()
                        title.lowercase(TurkishCasing.TR_LOCALE)
                            .replace(Regex("[^a-zçğıöşü0-9\\s]"), " ")
                            .split(Regex("\\s+"))
                            .filter { it.length >= 4 && !TurkishCasing.isCommonDictionaryWord(it) }
                            .forEach { tok -> tokenCounts[tok] = (tokenCounts[tok] ?: 0) + 1 }
                    }
                }
                val top = tokenCounts.entries.sortedByDescending { it.value }.map { it.key }.take(8)
                val result = KeywordResearchResult(
                    usedLiveApi = true,
                    query = cleanQ,
                    relatedTerms = top,
                    noteTr = "Resmi YouTube Data API v3 sorgusu kullanıldı (${top.size} ilgili terim · kota korumalı önbellek)."
                )
                cache[cacheKey] = CacheEntry(now + CACHE_TTL_MS, result)
                result
            }
        } catch (e: Exception) {
            KeywordResearchResult(
                usedLiveApi = false,
                query = cleanQ,
                relatedTerms = emptyList(),
                noteTr = "Trend araştırması yapılmadı (${e.javaClass.simpleName})."
            )
        }
    }
}

/**
 * V4.9+ SEO Studio Quality Control & Single-Clip SEO-Only Regeneration Engine (§09).
 * Regenerates SEO metadata without touching or re-encoding the clip MP4, validates BrandProfile rules,
 * enforces natural Turkish casing, and discloses trend-research status honestly.
 */
object SeoStudioEngine {

    private val FAKE_GUARANTEE_REGEX = Regex(
        """(?i)(%100\s*viral|garanti\s*(izlenme|viral)|milyon\s*izlenme\s*garanti|guaranteed\s*viral|100%\s*viral)"""
    )

    fun validateSeoPackage(
        seo: SeoPackage,
        clip: ClipCandidate,
        brandProfile: BrandProfile? = null
    ): SeoQcResult {
        val issues = mutableListOf<String>()
        val notes = mutableListOf<String>()
        var score = 100

        if (seo.primaryTitle.isBlank()) {
            issues += "Ana başlık boş."
            score -= 35
        }
        if (seo.primaryTitle.length > seo.platform.maxTitleChars) {
            issues += "Başlık ${seo.platform.shortLabel} üst sınırını (${seo.platform.maxTitleChars}) aşıyor."
            score -= 15
        }

        // Check for stray shouting ALL-CAPS common words like "SADECE"
        val combinedText = "${seo.primaryTitle} ${seo.coverHeadline} ${seo.description}"
        val strayCaps = combinedText.split(Regex("\\s+")).filter { tok ->
            val clean = tok.trim('.', ',', '!', '?', ':', ';', '"', '\'', '(', ')')
            val letters = clean.filter { it.isLetter() }
            letters.length >= 4 && letters.all { it.isUpperCase() } &&
                TurkishCasing.isCommonDictionaryWord(clean) &&
                !TurkishCasing.isLegitimateAllCapsToken(clean)
        }.distinct()
        if (strayCaps.isNotEmpty()) {
            issues += "Rastgele büyük harf hatası algılandı: ${strayCaps.joinToString(", ")}"
            score -= 20
        }

        // Check fake viral / view guarantee claims
        if (FAKE_GUARANTEE_REGEX.containsMatchIn(combinedText)) {
            issues += "Yanıltıcı viral / izlenme garantisi ifadesi yasaktır."
            score -= 25
        }

        // Check BrandProfile forbidden words
        val lowerCombined = combinedText.lowercase(TurkishCasing.TR_LOCALE)
        brandProfile?.forbiddenWords?.forEach { fw ->
            val cleanFw = fw.trim().lowercase(TurkishCasing.TR_LOCALE)
            if (cleanFw.isNotEmpty() && cleanFw in lowerCombined) {
                issues += "Marka profili yasaklı kelime içeriyor: '$fw'"
                score -= 20
            }
        }

        // Platform-accurate YouTube tags invariant
        val isYoutube = seo.platform == TargetPlatform.YOUTUBE_SHORTS || seo.platform == TargetPlatform.YOUTUBE_LANDSCAPE
        if (!isYoutube && seo.youtubeTags.isNotEmpty()) {
            issues += "${seo.platform.shortLabel} için YouTube etiket alanı boş olmalıdır."
            score -= 10
        }

        // Transcript grounding check
        val transcriptText = clip.subtitles.joinToString(" ") { it.text }.lowercase(TurkishCasing.TR_LOCALE)
        if (transcriptText.length > 25) {
            val titleTokens = seo.primaryTitle.lowercase(TurkishCasing.TR_LOCALE)
                .replace(Regex("[^a-zçğıöşü0-9\\s]"), " ")
                .split(Regex("\\s+"))
                .filter { it.length >= 4 && !TurkishCasing.isCommonDictionaryWord(it) }
            val grounded = titleTokens.isEmpty() || titleTokens.any { it in transcriptText }
            if (!grounded) {
                notes += "Başlık kelimeleri transkriptte birebir geçmiyor — içeriğe uygunluğunu kontrol edin."
                score -= 8
            }
        }

        if (seo.alternativeTitles.size >= 3) {
            notes += "${seo.alternativeTitles.size} farklı alternatif başlık hazır."
        }
        notes += seo.trendResearchNote

        val finalScore = score.coerceIn(0, 100)
        return SeoQcResult(
            passed = issues.isEmpty() && finalScore >= 70,
            score = finalScore,
            issues = issues,
            notes = notes
        )
    }

    /**
     * Regenerates ONLY the SEO package for a single clip (zero video re-encoding!), honoring BrandProfile
     * tone, CTA, forbidden words, and optional authorized YouTube keyword research.
     */
    fun regenerateSingleClipSeo(
        clip: ClipCandidate,
        platform: TargetPlatform,
        orchestrator: AIOrchestrator?,
        seoLanguage: LanguageOption = LanguageOption.TURKISH,
        brandProfile: BrandProfile? = null,
        keywordResearch: KeywordResearchResult? = null
    ): SeoPackage {
        val locale = if (seoLanguage == LanguageOption.ENGLISH) Locale.US else TurkishCasing.TR_LOCALE
        val rawTranscript = clip.subtitles.joinToString(" ") { it.text }
        val safeClip = clip.copy(
            title = PromptInjectionGuard.sanitizeUntrustedText(clip.title, 120),
            subtitles = if (rawTranscript.isBlank()) clip.subtitles else clip.subtitles.map {
                it.copy(text = PromptInjectionGuard.sanitizeUntrustedText(it.text, 400))
            }
        )

        var basePkg = if (orchestrator != null && orchestrator.hasAnyProviderFor(com.ravnex.clip.ai.Task.SEO)) {
            SeoGenerator.generateBatch(listOf(safeClip), platform, orchestrator, seoLanguage)[clip.id]
                ?: SeoGenerator.buildLocalFallback(safeClip, platform, seoLanguage, maxAlternatives = 5)
        } else {
            SeoGenerator.buildLocalFallback(safeClip, platform, seoLanguage, maxAlternatives = 5)
        }

        // Apply BrandProfile CTA, forbidden-word filtering, and optional authorized keyword enrichment
        val forbiddenLower = brandProfile?.forbiddenWords
            ?.map { it.trim().lowercase(locale) }
            ?.filter { it.isNotEmpty() }
            .orEmpty()

        fun scrubForbidden(s: String): String {
            var out = TurkishCasing.fixStrayAllCapsCommonWords(s, locale)
            for (fw in forbiddenLower) {
                out = out.replace(Regex("(?i)\\b${Regex.escape(fw)}\\b"), "").replace(Regex("\\s{2,}"), " ").trim()
            }
            return out
        }

        val cleanedPrimary = scrubForbidden(basePkg.primaryTitle).ifBlank { TurkishCasing.fixStrayAllCapsCommonWords(clip.title, locale) }.take(platform.maxTitleChars)
        val cleanedAlts = basePkg.alternativeTitles
            .map { scrubForbidden(it).take(platform.maxTitleChars) }
            .filter { it.length >= 6 && !it.equals(cleanedPrimary, ignoreCase = true) }
            .distinctBy { it.lowercase(locale) }
            .take(5)
        val cta = brandProfile?.ctaText?.trim().orEmpty()
        val descBase = scrubForbidden(basePkg.description)
        val finalDesc = if (cta.isNotEmpty() && cta !in descBase) "$descBase\n\n$cta".trim() else descBase

        val enrichedKeywords = if (keywordResearch?.usedLiveApi == true) {
            (basePkg.keywords + keywordResearch.relatedTerms).distinctBy { it.lowercase(locale) }.take(10)
        } else basePkg.keywords
        val isYoutube = platform == TargetPlatform.YOUTUBE_SHORTS || platform == TargetPlatform.YOUTUBE_LANDSCAPE
        val finalYtTags = if (isYoutube) {
            (basePkg.youtubeTags + (if (keywordResearch?.usedLiveApi == true) keywordResearch.relatedTerms else emptyList()))
                .distinctBy { it.lowercase(locale) }
                .take(12)
        } else emptyList()

        basePkg = basePkg.copy(
            clipId = clip.id,
            brandProfileId = brandProfile?.id.orEmpty(),
            primaryTitle = cleanedPrimary,
            alternativeTitles = cleanedAlts,
            description = finalDesc,
            keywords = enrichedKeywords,
            youtubeTags = finalYtTags,
            coverHeadline = TurkishCasing.formatCoverHeadline(scrubForbidden(basePkg.coverHeadline), locale = locale, forceUppercaseVisualStyle = false, maxChars = 36),
            trendResearchNote = keywordResearch?.noteTr ?: "Trend araştırması yapılmadı"
        )

        val qc = validateSeoPackage(basePkg, clip, brandProfile)
        return basePkg.copy(
            qcPassed = qc.passed,
            qcNotes = (qc.issues + qc.notes).take(5)
        )
    }
}
