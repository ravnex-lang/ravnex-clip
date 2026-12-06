package com.ravnex.clip

import com.ravnex.clip.integrations.RavnexProjectManifestExporter
import com.ravnex.clip.model.ClipCandidate
import com.ravnex.clip.model.CropKeyframe
import com.ravnex.clip.model.SubtitleCue
import com.ravnex.clip.model.VideoAspectRatio
import com.ravnex.clip.social.SocialAuthMode
import com.ravnex.clip.social.SocialOAuthManager
import com.ravnex.clip.social.SocialShareHub
import com.ravnex.clip.storage.PerformanceBenchmarkStore
import com.ravnex.clip.storage.PipelineBenchmarkRecord
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * V4.9+ Completion (4.9.2) M4 Verification Suite (A09, A10, A13):
 *  - Real Google / YouTube OAuth 2.0 PKCE URL, token exchange, refresh, revoke, and `channels.list?mine=true`
 *  - Streaming `SocialShareHub.uploadToYouTubeShorts` progress callback verification via MockWebServer
 *  - L2 `RavnexProjectManifestExporter` build -> import round-trip validation
 *  - `PerformanceBenchmarkStore` summary aggregation & zero-secret sanitized telemetry JSON export
 */
class V492SocialIntegrationsAndPerfTest {

    @Test
    fun googleOAuthPkceTokenExchangeRefreshRevokeAndChannelLookupWorkEndToEnd() {
        val (verifier, challenge, state) = SocialOAuthManager.generatePkceBundle()
        assertTrue(verifier.length >= 43)
        assertTrue(challenge.length >= 43)
        assertTrue(state.length >= 20)

        val authUrl = SocialOAuthManager.buildGoogleAuthorizeUrl(
            clientId = "12345.apps.googleusercontent.com",
            codeChallenge = challenge,
            state = state,
            includeAnalyticsScope = true
        )
        assertTrue(authUrl.startsWith(SocialOAuthManager.GOOGLE_AUTH_ENDPOINT))
        assertTrue("code_challenge_method=S256" in authUrl)
        assertTrue("ravnexclip%3A%2F%2Foauth%2Fyoutube" in authUrl)
        assertTrue("yt-analytics.readonly" in authUrl)
        assertEquals(SocialAuthMode.OAUTH_CONNECTED, SocialAuthMode.fromId("oauth_connected"))

        val server = MockWebServer()
        server.start()
        try {
            val http = OkHttpClient()
            // 1. Exchange code -> access + refresh tokens
            server.enqueue(MockResponse().setResponseCode(200).setBody(
                """{"access_token":"ya29.test_access_1","refresh_token":"1//test_refresh_1","expires_in":3600}"""
            ))
            val ex = SocialOAuthManager.exchangeAuthorizationCode(
                clientId = "12345.apps.googleusercontent.com",
                code = "auth_code_xyz",
                codeVerifier = verifier,
                tokenEndpoint = server.url("/token").toString(),
                http = http
            )
            assertTrue(ex.ok)
            assertEquals("ya29.test_access_1", ex.accessToken)
            assertEquals("1//test_refresh_1", ex.refreshToken)
            val exReq = server.takeRequest()
            val exBody = exReq.body.readUtf8()
            assertTrue("grant_type=authorization_code" in exBody)
            assertTrue("code_verifier=$verifier" in exBody)

            // 2. Refresh token
            server.enqueue(MockResponse().setResponseCode(200).setBody(
                """{"access_token":"ya29.test_access_2","expires_in":3600}"""
            ))
            val ref = SocialOAuthManager.refreshAccessToken(
                clientId = "12345.apps.googleusercontent.com",
                refreshToken = "1//test_refresh_1",
                tokenEndpoint = server.url("/token").toString(),
                http = http
            )
            assertTrue(ref.ok)
            assertEquals("ya29.test_access_2", ref.accessToken)
            server.takeRequest()

            // 3. Official channels.list?mine=true verification
            server.enqueue(MockResponse().setResponseCode(200).setBody(
                """{"items":[{"id":"UC_RAVNEX_1","snippet":{"title":"RAVNEX Studio","customUrl":"@ravnexstudio"},"statistics":{"subscriberCount":"1250","videoCount":"42"}}]}"""
            ))
            val ch = SocialOAuthManager.fetchMyYouTubeChannel(
                accessToken = "ya29.test_access_2",
                apiBaseUrl = server.url("/youtube/v3").toString(),
                http = http
            )
            assertTrue(ch.ok)
            assertEquals("UC_RAVNEX_1", ch.channelId)
            assertEquals("RAVNEX Studio", ch.title)
            assertEquals(42L, ch.videoCount)
            val chReq = server.takeRequest()
            assertEquals("Bearer ya29.test_access_2", chReq.getHeader("Authorization"))
            assertTrue(chReq.path!!.contains("mine=true"))

            // 4. Revoke token cleanly
            server.enqueue(MockResponse().setResponseCode(200))
            val (revoked, _) = SocialOAuthManager.revokeToken(
                token = "ya29.test_access_2",
                revokeEndpoint = server.url("/revoke").toString(),
                http = http
            )
            assertTrue(revoked)
            server.takeRequest()
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun youtubeResumableUploadStreamsMonotonicProgressCallback() {
        val server = MockWebServer()
        server.start()
        val tmpMp4 = File.createTempFile("ravnex_yt_prog_", ".mp4")
        try {
            tmpMp4.writeBytes(ByteArray(150_000) { (it % 251).toByte() })
            val sessionUrl = server.url("/upload_session/abc").toString()
            server.enqueue(MockResponse().setResponseCode(200).addHeader("Location", sessionUrl))
            server.enqueue(MockResponse().setResponseCode(200).setBody("""{"id":"YT_SHORTS_999"}"""))

            val progressEvents = mutableListOf<Pair<Long, Long>>()
            val res = SocialShareHub.uploadToYouTubeShorts(
                accessToken = "ya29.test_upload",
                videoFile = tmpMp4,
                title = "Test Short",
                description = "Açıklama",
                tags = listOf("test"),
                privacyStatus = "private",
                uploadBaseUrl = server.url("/upload/youtube/v3").toString(),
                httpClient = OkHttpClient(),
                onProgress = { sent, total -> progressEvents += (sent to total) }
            )
            assertTrue(res.ok)
            assertEquals("YT_SHORTS_999", res.videoId)
            assertTrue("Expected >= 2 chunked progress callbacks", progressEvents.size >= 2)
            assertEquals(tmpMp4.length(), progressEvents.last().first)
            assertEquals(tmpMp4.length(), progressEvents.last().second)
            // Monotonic verification
            for (i in 1 until progressEvents.size) {
                assertTrue(progressEvents[i].first >= progressEvents[i - 1].first)
            }
        } finally {
            tmpMp4.delete()
            server.shutdown()
        }
    }

    @Test
    fun l2RavnexProjectManifestExportsAndImportsCleanRoundTrip() {
        val clip = ClipCandidate(
            id = "clip_l2_test",
            index = 2,
            title = "Oyun Highlight",
            startMs = 12_000L,
            endMs = 45_000L,
            score = 88f,
            reason = "Yüksek enerji",
            selectionSource = "Test",
            aspectRatio = VideoAspectRatio.VERTICAL_9_16,
            outputWidth = 1080,
            outputHeight = 1920,
            subtitleTimingOffsetMs = -120L,
            cropTrack = listOf(CropKeyframe(0L, 0.5f, 0.45f, 1.0f), CropKeyframe(5000L, 0.58f, 0.44f, 1.05f)),
            subtitles = listOf(SubtitleCue(startMs = 0L, endMs = 3000L, text = "Merhaba dünya!"))
        )
        val rawJson = RavnexProjectManifestExporter.buildManifestJson(clip)
        val parsed = RavnexProjectManifestExporter.importManifestJson(rawJson)
        assertNotNull(parsed)
        assertEquals(RavnexProjectManifestExporter.SCHEMA_VERSION, parsed!!.schemaVersion)
        assertEquals("clip_l2_test", parsed.clipId)
        assertEquals(12_000L, parsed.startMs)
        assertEquals(45_000L, parsed.endMs)
        assertEquals(1080, parsed.outputWidth)
        assertEquals(1920, parsed.outputHeight)
        assertEquals(2, parsed.keyframeCount)
        assertEquals(1, parsed.subtitleCueCount)
        assertEquals(-120L, parsed.timingOffsetMs)
    }

    @Test
    fun performanceBenchmarkStoreAggregatesAndExportsSanitizedTelemetryJson() {
        val runs = listOf(
            PipelineBenchmarkRecord(
                runId = "run_2", recordedAtMs = 2000L, appVersion = "4.9.2",
                sourceDurationSec = 180, sourceResolutionLabel = "1920×1080@60fps",
                outputResolutionLabel = "9:16 1080p@60fps", clipCountProduced = 3,
                gpuEncodeMs = 14_000L, totalMs = 28_000L, asrCacheHit = true,
                peakHeapMb = 240, thermalStatusLabel = "LIGHT (Hafif)",
                vadBackend = "Silero-VAD-v5-ONNX", asdBackend = "LR-ASD-ONNX"
            ),
            PipelineBenchmarkRecord(
                runId = "run_1", recordedAtMs = 1000L, appVersion = "4.9.2",
                sourceDurationSec = 180, sourceResolutionLabel = "1920×1080@60fps",
                outputResolutionLabel = "9:16 1080p@60fps", clipCountProduced = 3,
                gpuEncodeMs = 16_000L, totalMs = 42_000L, asrCacheHit = false,
                peakHeapMb = 310, thermalStatusLabel = "NONE (Serin)",
                vadBackend = "Deterministic-Energy-VAD", asdBackend = "LR-ASD-ONNX"
            )
        )
        val summary = PerformanceBenchmarkStore.summarize(runs)
        assertEquals(2, summary.totalRuns)
        assertEquals(35.0, summary.avgTotalSec, 0.01)
        assertEquals(15.0, summary.avgGpuEncodeSec, 0.01)
        assertEquals(50, summary.asrCacheHitRatePct)
        assertEquals(310, summary.maxPeakHeapMb)
        assertEquals("LIGHT (Hafif)", summary.lastThermalStatus)

        val json = PerformanceBenchmarkStore.buildSanitizedExportJson(runs)
        assertTrue(json.contains("ravnex-clip-performance-telemetry"))
        assertTrue(json.contains("Silero-VAD-v5-ONNX"))
        assertFalse("Telemetry export must never leak API keys or tokens", json.contains("gsk_") || json.contains("ya29."))
    }
}
