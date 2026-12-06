package com.ravnex.clip

import com.ravnex.clip.integrations.AdobeFireflyContractAdapter
import com.ravnex.clip.integrations.CanvaConnectContractAdapter
import com.ravnex.clip.integrations.ContractStatus
import com.ravnex.clip.integrations.EditorIntegrationRegistry
import com.ravnex.clip.integrations.RavnexProjectManifestExporter
import com.ravnex.clip.model.ClipCandidate
import com.ravnex.clip.model.CropKeyframe
import com.ravnex.clip.model.ExportConfig
import com.ravnex.clip.model.SubtitleCue
import com.ravnex.clip.model.TargetPlatform
import com.ravnex.clip.social.AnalyticsFeedbackEngine
import com.ravnex.clip.social.CapabilitySupport
import com.ravnex.clip.social.PostMetricsSnapshot
import com.ravnex.clip.social.PostPerformanceRecord
import com.ravnex.clip.social.PublicationQueueEngine
import com.ravnex.clip.social.PublicationQueueStore
import com.ravnex.clip.social.PublishItemState
import com.ravnex.clip.social.PublishPreflightBlockReason
import com.ravnex.clip.social.SocialCapabilityMatrix
import com.ravnex.clip.social.SocialShareHub
import com.ravnex.clip.social.YouTubeAnalyticsAdapter
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * V4.9+ Milestone D Test Suite (§12, §13, §14):
 *  - PublicationQueueEngine approval invalidation, account mismatch, active lease, UNCERTAIN crash guard, duplicate block
 *  - Real MockWebServer YouTube Data API v3 resumable upload + publishAt + thumbnails.set + video statistics (N/A honesty)
 *  - AnalyticsFeedbackEngine 5-sample minimum guard & descriptive preference hints
 *  - L1/L2/L3 EditorIntegrationRegistry, RavnexProjectManifestExporter JSON manifest, Canva & Adobe contract honesty
 */
class V49PlusSocialAndIntegrationsTest {

    @Test
    fun publicationQueueEnforcesApprovalInvalidationIdempotencyLeaseAndCrashSafety() {
        // Auto-publish is STRICTLY OFF by default!
        assertFalse("ExportConfig.autoPublishEnabled MUST default OFF", ExportConfig().autoPublishEnabled)

        val clip = ClipCandidate(
            id = "clip-pub-1",
            index = 1,
            sourceDisplayName = "YayinTest.mp4",
            title = "İlk Klip",
            startMs = 0L,
            endMs = 25_000L,
            score = 90f,
            reason = "Güçlü giriş",
            selectionSource = "AI",
            outputFile = File("/tmp/dummy_pub.mp4")
        )
        val draft = PublicationQueueEngine.createDraftFromClip(clip, TargetPlatform.YOUTUBE_SHORTS, accountId = "channel_ravnex")
        assertEquals(PublishItemState.REVIEW, draft.state)
        assertFalse("Unapproved draft must NOT have valid approval", draft.isApprovalValid)

        // 1. Unapproved item is strictly blocked
        val preUnapproved = PublicationQueueEngine.checkPreflight(
            draft, listOf(draft), activeAccountId = "channel_ravnex", fileExistsCheck = { true }
        )
        assertFalse(preUnapproved.allowed)
        assertEquals(PublishPreflightBlockReason.NOT_APPROVED, preUnapproved.reason)

        // 2. Explicit approval binds SHA-256 fingerprint -> preflight passes!
        val approved = PublicationQueueEngine.approve(draft, nowMs = 10_000L)
        assertEquals(PublishItemState.APPROVED, approved.state)
        assertTrue(approved.isApprovalValid)
        val preOk = PublicationQueueEngine.checkPreflight(
            approved, listOf(approved), activeAccountId = "channel_ravnex", nowMs = 10_500L, fileExistsCheck = { true }
        )
        assertTrue("Approved unchanged item must pass preflight", preOk.allowed)

        // 3. Account mismatch guard prevents cross-channel posting!
        val preWrongAcct = PublicationQueueEngine.checkPreflight(
            approved, listOf(approved), activeAccountId = "channel_ezgi", nowMs = 10_500L, fileExistsCheck = { true }
        )
        assertFalse(preWrongAcct.allowed)
        assertEquals(PublishPreflightBlockReason.ACCOUNT_MISMATCH, preWrongAcct.reason)

        // 4. Editing ANY publish field IMMEDIATELY invalidates prior approval!
        val editedAfterApprove = PublicationQueueEngine.editAndInvalidateApprovalIfChanged(approved, {
            it.copy(title = "Değiştirilmiş Başlık")
        })
        assertEquals(PublishItemState.REVIEW, editedAfterApprove.state)
        assertFalse("Editing title MUST invalidate approval immediately!", editedAfterApprove.isApprovalValid)
        assertEquals(
            PublishPreflightBlockReason.NOT_APPROVED,
            PublicationQueueEngine.checkPreflight(editedAfterApprove, listOf(editedAfterApprove), "channel_ravnex", fileExistsCheck = { true }).reason
        )

        // 5. Active upload lease prevents concurrent duplicate upload!
        val leased = PublicationQueueEngine.acquireUploadLease(approved, workerId = "worker_A", nowMs = 20_000L)
        val preLeased = PublicationQueueEngine.checkPreflight(leased, listOf(leased), "channel_ravnex", nowMs = 25_000L, fileExistsCheck = { true })
        assertFalse(preLeased.allowed)
        assertEquals(PublishPreflightBlockReason.NOT_APPROVED, preLeased.reason) // state is UPLOADING

        // 6. Network drop moves item to UNCERTAIN so blind retry NEVER causes duplicate post!
        val uncertain = PublicationQueueEngine.markUncertainAfterNetworkDrop(leased, "https://upload.example/session/1", "Ağ koptu")
        assertEquals(PublishItemState.UNCERTAIN, uncertain.state)
        val preUncertain = PublicationQueueEngine.checkPreflight(uncertain, listOf(uncertain), "channel_ravnex", fileExistsCheck = { true })
        assertFalse(preUncertain.allowed)
        assertEquals(PublishPreflightBlockReason.UNCERTAIN_NEEDS_RECONCILE, preUncertain.reason)

        // 7. Published item blocks duplicate item with same idempotency key!
        val published = PublicationQueueEngine.markPublished(leased, remotePostId = "yt_vid_999", watchUrl = "https://youtube.com/shorts/yt_vid_999")
        val dupApproved = PublicationQueueEngine.approve(
            PublicationQueueEngine.createDraftFromClip(clip, TargetPlatform.YOUTUBE_SHORTS, accountId = "channel_ravnex")
        )
        val preDup = PublicationQueueEngine.checkPreflight(
            dupApproved, listOf(published, dupApproved), activeAccountId = "channel_ravnex", fileExistsCheck = { true }
        )
        assertFalse("Duplicate upload for already published clip+account MUST be blocked!", preDup.allowed)
        assertEquals(PublishPreflightBlockReason.DUPLICATE_ALREADY_PUBLISHED, preDup.reason)

        // 8. Queue JSON serialization roundtrip
        val restored = PublicationQueueStore.deserialize(PublicationQueueStore.serialize(listOf(published, uncertain)))
        assertEquals(2, restored.size)
        assertEquals("yt_vid_999", restored[0].remotePostId)
        assertEquals(PublishItemState.UNCERTAIN, restored[1].state)
    }

    @Test
    fun mockWebServerYouTubeUploadWithPublishAtThumbnailAndAnalyticsHonestyPass() {
        val server = MockWebServer()
        server.start()
        val tmpVideo = File(System.getProperty("java.io.tmpdir"), "ravnex_yt_vid_${System.nanoTime()}.mp4")
        val tmpCover = File(System.getProperty("java.io.tmpdir"), "ravnex_yt_cov_${System.nanoTime()}.jpg")
        try {
            tmpVideo.writeBytes(ByteArray(8192) { 0x42 })
            tmpCover.writeBytes(ByteArray(2048) { 0x24 })

            val baseUploadUrl = server.url("/upload/youtube/v3").toString().trimEnd('/')
            val sessionPutUrl = server.url("/upload/session/abc123").toString()

            // Enqueue: (1) resumable session init -> Location header, (2) PUT mp4 -> videoId, (3) POST thumbnails/set -> 200
            server.enqueue(MockResponse().setResponseCode(200).addHeader("Location", sessionPutUrl))
            server.enqueue(MockResponse().setResponseCode(200).setBody("""{"id":"YT_SHORT_49P"}"""))
            server.enqueue(MockResponse().setResponseCode(200).setBody("""{"items":[{"default":{"url":"https://i.ytimg.com/thumb.jpg"}}]}"""))

            val res = SocialShareHub.uploadToYouTubeShorts(
                accessToken = "ya29.mock_token",
                videoFile = tmpVideo,
                title = "Doğal Türkçe Başlık",
                description = "Açıklama metni",
                tags = listOf("shorts", "vpn"),
                privacyStatus = "public", // MUST be forced to "private" because publishAtIsoUtc is supplied!
                publishAtIsoUtc = "2026-12-12T18:00:00Z",
                coverImageFile = tmpCover,
                uploadBaseUrl = baseUploadUrl,
                httpClient = OkHttpClient()
            )
            assertTrue("Scheduled YouTube upload must succeed: ${res.messageTr}", res.ok)
            assertEquals("YT_SHORT_49P", res.videoId)
            assertTrue("Custom cover thumbnail must upload via thumbnails.set", res.thumbnailUploaded)

            // Verify init request payload enforced privacyStatus=private + publishAt!
            val req1 = server.takeRequest()
            val req1Json = JSONObject(req1.body.readUtf8())
            assertEquals("private", req1Json.getJSONObject("status").getString("privacyStatus"))
            assertEquals("2026-12-12T18:00:00Z", req1Json.getJSONObject("status").getString("publishAt"))
            val req2 = server.takeRequest()
            assertEquals("PUT", req2.method)
            val req3 = server.takeRequest()
            assertTrue("Third request hits thumbnails/set", req3.path!!.contains("thumbnails/set"))

            // Verify YouTubeAnalyticsAdapter keeps unavailable metrics strictly NULL -> "N/A" (NEVER 0!)
            server.enqueue(
                MockResponse().setResponseCode(200).setBody(
                    """{"items":[{"id":"YT_SHORT_49P","statistics":{"viewCount":"1420","likeCount":"95"}}]}"""
                )
            )
            val analyticsUrl = server.url("/youtube/v3").toString().trimEnd('/')
            val fetch = YouTubeAnalyticsAdapter(OkHttpClient(), baseUrl = analyticsUrl)
                .fetchVideoStatistics("YT_SHORT_49P", "ya29.mock_token")
            assertTrue(fetch.ok)
            val snap = fetch.snapshot!!
            assertEquals(1420L, snap.views)
            assertEquals(95L, snap.likes)
            assertNull("Missing commentCount MUST stay null (not 0!)", snap.comments)
            assertNull("Unavailable completionRate MUST stay null (not 0!)", snap.completionRate)
            assertEquals("N/A", snap.formatNullableLong(snap.comments))
            assertEquals("N/A", snap.formatNullableFloat(snap.completionRate, "%"))
        } finally {
            server.shutdown()
            tmpVideo.delete()
            tmpCover.delete()
        }
    }

    @Test
    fun analyticsFeedbackGuardCapabilityMatrixAndL1L2L3IntegrationsAreHonest() {
        // 1. AnalyticsFeedbackEngine below 5 samples MUST report insufficient data!
        val fewRecords = (1..3).map { i ->
            PostPerformanceRecord(
                "r$i", "c$i", "p$i", "youtube_shorts", 30,
                snapshots = listOf(PostMetricsSnapshot("p$i", "youtube_shorts", views = 500L * i))
            )
        }
        val repFew = AnalyticsFeedbackEngine.evaluate(fewRecords)
        assertFalse(repFew.hasEnoughData)
        assertTrue(repFew.summaryTr.contains("Öğrenme için veri yetersiz"))
        assertTrue(repFew.manualPreferenceHints.isEmpty())

        // >= 5 samples produces honest descriptive hints
        val enoughRecords = (1..6).map { i ->
            PostPerformanceRecord(
                "r$i", "c$i", "p$i", "youtube_shorts",
                durationSec = if (i <= 3) 32 else 55,
                coverTemplateId = if (i <= 3) "clean_premium" else "gaming_action",
                snapshots = listOf(PostMetricsSnapshot("p$i", "youtube_shorts", views = if (i <= 3) 2200L else 900L))
            )
        }
        val repEnough = AnalyticsFeedbackEngine.evaluate(enoughRecords)
        assertTrue(repEnough.hasEnoughData)
        assertTrue(repEnough.manualPreferenceHints.isNotEmpty())

        // 2. Social Capability Matrix honesty: YouTube official API, Instagram/TikTok never fake schedule API
        val ytRow = SocialCapabilityMatrix.forPlatform(TargetPlatform.YOUTUBE_SHORTS)
        assertEquals(CapabilitySupport.SUPPORTED_OFFICIAL_API, ytRow.schedule)
        val igRow = SocialCapabilityMatrix.forPlatform(TargetPlatform.INSTAGRAM_REELS)
        assertEquals(CapabilitySupport.UNAVAILABLE, igRow.schedule)
        val ttRow = SocialCapabilityMatrix.forPlatform(TargetPlatform.TIKTOK)
        assertEquals(CapabilitySupport.UNAVAILABLE, ttRow.schedule)

        // 3. L1 / L2 / L3 Editor Integration Registry & open RAVNEX Project Manifest (.json)
        val appIds = EditorIntegrationRegistry.allApps.map { it.id }.toSet()
        assertTrue(setOf("capcut", "alight_motion", "vn_editor", "node_video", "photoshop_express", "canva", "adobe_express_firefly").all { it in appIds })

        val sampleClip = ClipCandidate(
            id = "clip-l2-1",
            index = 1,
            sourceDisplayName = "Video.mp4",
            title = "Manifest Test",
            startMs = 5_000L,
            endMs = 35_000L,
            score = 85f,
            reason = "Test",
            selectionSource = "AI",
            subtitles = listOf(SubtitleCue(startMs = 0L, endMs = 3_000L, text = "Merhaba dünya")),
            cropTrack = listOf(CropKeyframe(timeMs = 0L, centerX = 0.5f, centerY = 0.45f, zoom = 1.1f))
        )
        val manifestObj = JSONObject(RavnexProjectManifestExporter.buildManifestJson(sampleClip))
        assertEquals("ravnex-clip-project-manifest", manifestObj.getString("format"))
        assertEquals(1, manifestObj.getInt("schemaVersion"))
        assertEquals(1, manifestObj.getJSONObject("framing").getInt("keyframeCount"))
        assertEquals(1, manifestObj.getJSONObject("subtitles").getJSONArray("cues").length())

        // 4. L3 Contracts strictly disclose BACKEND_REQUIRED / NOT_CONFIGURED / PLAN_REQUIRED
        assertEquals(ContractStatus.BACKEND_REQUIRED, CanvaConnectContractAdapter.probeContract(null, null, hasBackendBroker = false).status)
        assertEquals(ContractStatus.NOT_CONFIGURED, AdobeFireflyContractAdapter.probeContract(null, null).status)
        assertEquals(ContractStatus.PLAN_REQUIRED, AdobeFireflyContractAdapter.probeContract("cid", "tok").status)
    }
}
