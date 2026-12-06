package com.ravnex.clip.social

import com.ravnex.clip.model.TargetPlatform

enum class CapabilitySupport(val labelTr: String) {
    SUPPORTED_OFFICIAL_API("Resmi API Destekli"),
    REQUIRES_APP_REVIEW_OR_BUSINESS("Resmi API (App Review / İşletme Hesabı Gerekli)"),
    MANUAL_SHARE_PACKAGE_ONLY("Tek Dokunuş Paylaşım Paketi"),
    UNAVAILABLE("Resmi API Yok")
}

data class PlatformCapabilityRow(
    val platform: TargetPlatform,
    val displayName: String,
    val auth: CapabilitySupport,
    val upload: CapabilitySupport,
    val draft: CapabilitySupport,
    val publish: CapabilitySupport,
    val schedule: CapabilitySupport,
    val thumbnail: CapabilitySupport,
    val metadata: CapabilitySupport,
    val analytics: CapabilitySupport,
    val officialLimitationTr: String
)

/**
 * Truthful 2026 Social Platform Capability Matrix (§12).
 * NEVER claims unsupported direct publishing, scheduling, or analytics on Instagram/Facebook/TikTok!
 */
object SocialCapabilityMatrix {

    val rows: List<PlatformCapabilityRow> = listOf(
        PlatformCapabilityRow(
            platform = TargetPlatform.YOUTUBE_SHORTS,
            displayName = "YouTube / Shorts",
            auth = CapabilitySupport.SUPPORTED_OFFICIAL_API,
            upload = CapabilitySupport.SUPPORTED_OFFICIAL_API,
            draft = CapabilitySupport.SUPPORTED_OFFICIAL_API, // uploaded as private
            publish = CapabilitySupport.SUPPORTED_OFFICIAL_API,
            schedule = CapabilitySupport.SUPPORTED_OFFICIAL_API, // status.publishAt + privacyStatus=private
            thumbnail = CapabilitySupport.SUPPORTED_OFFICIAL_API, // thumbnails.set
            metadata = CapabilitySupport.SUPPORTED_OFFICIAL_API,
            analytics = CapabilitySupport.SUPPORTED_OFFICIAL_API, // videos.list statistics / Analytics API
            officialLimitationTr = "Resmi YouTube Data API v3 (OAuth youtube.upload). Doğrulanmamış istemcilerde yüklenen videolar Google politikası gereği 'private' başlar; özel kapak için doğrulanmış kanal gerekir."
        ),
        PlatformCapabilityRow(
            platform = TargetPlatform.INSTAGRAM_REELS,
            displayName = "Instagram Reels",
            auth = CapabilitySupport.REQUIRES_APP_REVIEW_OR_BUSINESS,
            upload = CapabilitySupport.REQUIRES_APP_REVIEW_OR_BUSINESS,
            draft = CapabilitySupport.UNAVAILABLE,
            publish = CapabilitySupport.REQUIRES_APP_REVIEW_OR_BUSINESS,
            schedule = CapabilitySupport.UNAVAILABLE,
            thumbnail = CapabilitySupport.REQUIRES_APP_REVIEW_OR_BUSINESS,
            metadata = CapabilitySupport.REQUIRES_APP_REVIEW_OR_BUSINESS,
            analytics = CapabilitySupport.REQUIRES_APP_REVIEW_OR_BUSINESS,
            officialLimitationTr = "Instagram Graph API yalnız İşletme/İçerik Üretici hesabı, bağlı Facebook Sayfası, Meta App Review ve videonun herkese açık HTTPS sunucuda barındırılmasını şart koşar. Cihaz içi güvenli çözüm: Tek Dokunuş Paylaşım Paketi."
        ),
        PlatformCapabilityRow(
            platform = TargetPlatform.FACEBOOK_REELS,
            displayName = "Facebook Reels",
            auth = CapabilitySupport.REQUIRES_APP_REVIEW_OR_BUSINESS,
            upload = CapabilitySupport.REQUIRES_APP_REVIEW_OR_BUSINESS,
            draft = CapabilitySupport.REQUIRES_APP_REVIEW_OR_BUSINESS,
            publish = CapabilitySupport.REQUIRES_APP_REVIEW_OR_BUSINESS,
            schedule = CapabilitySupport.REQUIRES_APP_REVIEW_OR_BUSINESS,
            thumbnail = CapabilitySupport.MANUAL_SHARE_PACKAGE_ONLY,
            metadata = CapabilitySupport.REQUIRES_APP_REVIEW_OR_BUSINESS,
            analytics = CapabilitySupport.REQUIRES_APP_REVIEW_OR_BUSINESS,
            officialLimitationTr = "Facebook Reels API kişisel profilleri değil yalnız yönetilen Sayfaları ve Meta App Review onayını destekler. Kişisel kullanım için Tek Dokunuş Paylaşım Paketi hazırdır."
        ),
        PlatformCapabilityRow(
            platform = TargetPlatform.TIKTOK,
            displayName = "TikTok",
            auth = CapabilitySupport.REQUIRES_APP_REVIEW_OR_BUSINESS,
            upload = CapabilitySupport.REQUIRES_APP_REVIEW_OR_BUSINESS,
            draft = CapabilitySupport.REQUIRES_APP_REVIEW_OR_BUSINESS,
            publish = CapabilitySupport.REQUIRES_APP_REVIEW_OR_BUSINESS,
            schedule = CapabilitySupport.UNAVAILABLE,
            thumbnail = CapabilitySupport.MANUAL_SHARE_PACKAGE_ONLY,
            metadata = CapabilitySupport.REQUIRES_APP_REVIEW_OR_BUSINESS,
            analytics = CapabilitySupport.REQUIRES_APP_REVIEW_OR_BUSINESS,
            officialLimitationTr = "TikTok Content Posting API geliştirici uygulama incelemesi (audit) gerektirir; onaysız uygulamalar yalnızca özel/taslak modda kısıtlanır ve zamanlama API'si sunmaz. Tek Dokunuş Paylaşım Paketi anında çalışır."
        )
    )

    fun forPlatform(platform: TargetPlatform): PlatformCapabilityRow =
        rows.firstOrNull { it.platform == platform }
            ?: if (platform == TargetPlatform.YOUTUBE_LANDSCAPE) rows.first()
            else rows.firstOrNull { it.platform == TargetPlatform.INSTAGRAM_REELS } ?: rows.first()
}
