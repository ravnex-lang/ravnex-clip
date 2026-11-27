package com.ravnex.clip

import com.ravnex.clip.ai.AIOrchestrator
import com.ravnex.clip.ai.ApiKeyStore
import com.ravnex.clip.ai.HighlightSelectionMath
import com.ravnex.clip.ai.ModelCatalog
import com.ravnex.clip.ai.ModelCatalogParser
import com.ravnex.clip.ai.Provider
import com.ravnex.clip.ai.StageState
import com.ravnex.clip.ai.Task
import com.ravnex.clip.crop.CropTrackMath
import com.ravnex.clip.crop.DetectedFaceSample
import com.ravnex.clip.crop.RawFrameFocus
import com.ravnex.clip.model.ClipCandidate
import com.ravnex.clip.model.ClipStatus
import com.ravnex.clip.model.CropMode
import com.ravnex.clip.model.JobRecord
import com.ravnex.clip.model.SubtitleCue
import com.ravnex.clip.model.SubtitlePosition
import com.ravnex.clip.model.SubtitlePreset
import com.ravnex.clip.model.SubtitleWord
import com.ravnex.clip.model.TargetPlatform
import com.ravnex.clip.seo.SeoGenerator
import com.ravnex.clip.storage.JobHistoryStore
import com.ravnex.clip.subtitle.SubtitleLayoutMath
import com.ravnex.clip.subtitle.SubtitleParser
import com.ravnex.clip.video.AudioChunk
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class RavnexCoreUnitTest {

    // 1. ModelCatalogParser: Gemini, Groq, NVIDIA, OpenRouter retired model filtering
    @Test
    fun geminiCatalogFiltersRetired15AndNonChatModels() {
        val body = """
            {
              "models": [
                {"name": "models/gemini-1.5-flash", "supportedGenerationMethods": ["generateContent"]},
                {"name": "models/gemini-1.5-pro", "supportedGenerationMethods": ["generateContent"]},
                {"name": "models/text-embedding-004", "supportedGenerationMethods": ["embedContent"]},
                {"name": "models/gemini-2.5-flash-tts", "supportedGenerationMethods": ["generateContent"]},
                {"name": "models/gemini-2.5-flash-image", "supportedGenerationMethods": ["generateContent"]},
                {"name": "models/gemini-2.5-pro", "supportedGenerationMethods": ["generateContent"]},
                {"name": "models/gemini-2.5-flash-lite", "supportedGenerationMethods": ["generateContent"]},
                {"name": "models/gemini-3.8-flash", "supportedGenerationMethods": ["generateContent"]}
              ]
            }
        """.trimIndent()

        val (chat, _) = ModelCatalogParser.parseModels(Provider.GEMINI, body)
        assertFalse("gemini-1.5-flash" in chat)
        assertFalse("gemini-1.5-pro" in chat)
        assertFalse("gemini-2.5-flash-tts" in chat)
        assertFalse("gemini-2.5-flash-image" in chat)
        assertTrue("gemini-2.5-flash-lite" in chat)
        assertTrue("gemini-3.8-flash" in chat)
        assertEquals("gemini-2.5-flash-lite", chat.first())
    }

    @Test
    fun groqCatalogFiltersDeprecatedAndOrpheusAndSeparatesWhisper() {
        val body = """
            {
              "data": [
                {"id": "mixtral-8x7b-32768", "active": true},
                {"id": "llama-3.1-70b-versatile", "active": true},
                {"id": "canopylabs/orpheus-v1-english", "active": true},
                {"id": "meta-llama/llama-prompt-guard-2-22m", "active": true},
                {"id": "openai/gpt-oss-safeguard-20b", "active": true},
                {"id": "whisper-large-v3", "active": true},
                {"id": "whisper-large-v3-turbo", "active": true},
                {"id": "llama-3.1-8b-instant", "active": true},
                {"id": "llama-3.3-70b-versatile", "active": true},
                {"id": "openai/gpt-oss-120b", "active": true}
              ]
            }
        """.trimIndent()

        val (chat, whisper) = ModelCatalogParser.parseModels(Provider.GROQ, body)
        assertFalse("mixtral-8x7b-32768" in chat)
        assertFalse("llama-3.1-70b-versatile" in chat)
        assertFalse("canopylabs/orpheus-v1-english" in chat)
        assertFalse("meta-llama/llama-prompt-guard-2-22m" in chat)
        assertFalse("openai/gpt-oss-safeguard-20b" in chat)
        assertEquals("llama-3.3-70b-versatile", chat.first())
        assertEquals(listOf("whisper-large-v3-turbo", "whisper-large-v3"), whisper)
    }

    // 2. OpenRouter STRICT $0 / :free pricing filter (Section 11 Zero Extra Cost)
    @Test
    fun openRouterStrictFreeFilterRejectsPaidModelsAndKeepsOnlyZeroPricing() {
        val orBody = """
            {"data":[
                {"id":"anthropic/claude-sonnet-4.5","pricing":{"prompt":"0.000003","completion":"0.000015"}},
                {"id":"openai/gpt-4o-mini","pricing":{"prompt":"0.00000015","completion":"0.0000006"}},
                {"id":"openrouter/free","pricing":{"prompt":"0","completion":"0"}},
                {"id":"meta-llama/llama-3.3-70b-instruct:free","pricing":{"prompt":"0","completion":"0"}},
                {"id":"google/gemma-3-27b-zero","pricing":{"prompt":"0.0","completion":"0.0"}}
            ]}
        """.trimIndent()

        val detailed = ModelCatalogParser.parseModelsDetailed(Provider.OPENROUTER, orBody)
        assertFalse("Paid Claude must NEVER enter verifiedFreeChat", "anthropic/claude-sonnet-4.5" in detailed.verifiedFreeChat)
        assertFalse("Paid GPT-4o-mini must NEVER enter verifiedFreeChat", "openai/gpt-4o-mini" in detailed.verifiedFreeChat)
        assertTrue("openrouter/free must be accepted", "openrouter/free" in detailed.verifiedFreeChat)
        assertTrue(":free model must be accepted", "meta-llama/llama-3.3-70b-instruct:free" in detailed.verifiedFreeChat)
        assertTrue("0.0 pricing model must be accepted", "google/gemma-3-27b-zero" in detailed.verifiedFreeChat)
    }

    // 3. Free-Only Mode blocks Paid APIs (OpenAI, Claude, DeepSeek, Moonshot) unless opted in!
    @Test
    fun freeOnlyModeBlocksPaidProvidersUnlessExplicitlyOptedIn() {
        val orchLocked = AIOrchestrator(
            keyProvider = {
                when (it) {
                    Provider.OPENAI, Provider.CLAUDE, Provider.DEEPSEEK, Provider.MOONSHOT -> "sk-paid-test"
                    else -> null
                }
            },
            freeOnlyModeProvider = { true },
            paidAllowedProvider = { false }
        )
        assertFalse("Paid APIs must be blocked in Free-Only Mode", orchLocked.hasAnyProviderFor(Task.CONTENT_ANALYSIS))
        assertFalse("Paid OpenAI Whisper must be blocked in Free-Only Mode", orchLocked.hasAnyProviderFor(Task.TRANSCRIPTION))

        val orchOptedIn = AIOrchestrator(
            keyProvider = { if (it == Provider.CLAUDE) "sk-ant-opted" else null },
            freeOnlyModeProvider = { true },
            paidAllowedProvider = { it == Provider.CLAUDE }
        )
        assertTrue("Explicitly opted-in paid provider should be permitted", orchOptedIn.hasAnyProviderFor(Task.CONTENT_ANALYSIS))
    }

    // 4. AIOrchestrator self-heals from HTTP 404 via live /models
    @Test
    fun orchestratorSelfHealsFromHttp404() {
        val server = MockWebServer()
        server.start()
        try {
            val baseUrl = server.url("/v1").toString().trimEnd('/')
            server.enqueue(MockResponse().setResponseCode(200).setBody(
                """{"models":[
                    {"name":"models/gemini-2.5-flash-lite","supportedGenerationMethods":["generateContent"]},
                    {"name":"models/gemini-3.8-flash","supportedGenerationMethods":["generateContent"]}
                ]}"""
            ))
            server.enqueue(MockResponse().setResponseCode(404).setBody("""{"error":"Model not found"}"""))
            server.enqueue(MockResponse().setResponseCode(200).setBody(
                """{"candidates":[{"content":{"parts":[{"text":"Başarılı yanıt"}]}}]}"""
            ))

            val orch = AIOrchestrator(
                keyProvider = { if (it == Provider.GEMINI) "test-gemini-key" else null },
                baseUrlOverrides = mapOf(Provider.GEMINI to baseUrl),
                catalog = ModelCatalog(OkHttpClient()),
                http = OkHttpClient()
            )
            val result = orch.complete(Task.CONTENT_ANALYSIS, "Merhaba")
            assertEquals(Provider.GEMINI, result.provider)
            assertEquals("gemini-3.8-flash", result.model)
            assertEquals("Başarılı yanıt", result.text)
        } finally {
            server.shutdown()
        }
    }

    // 5. 4-Stage Connection Test: HTTP 402, HTTP 429, HTTP 400 NEVER show green/ok!
    @Test
    fun fourStageTestNeverMarksHttp402Or429Or400AsOk() {
        val server = MockWebServer()
        server.start()
        try {
            val baseUrl = server.url("/v1").toString().trimEnd('/')

            // DeepSeek: /models 200 OK, chat returns HTTP 402 Insufficient Balance -> MUST NOT BE OK!
            server.enqueue(MockResponse().setResponseCode(200).setBody("""{"data":[{"id":"deepseek-chat"}]}"""))
            server.enqueue(MockResponse().setResponseCode(402).setBody("""{"error":{"message":"Insufficient Balance"}}"""))
            val dsOrch = AIOrchestrator(
                keyProvider = { "sk-ds" },
                freeOnlyModeProvider = { false },
                paidAllowedProvider = { true },
                baseUrlOverrides = mapOf(Provider.DEEPSEEK to baseUrl),
                catalog = ModelCatalog(OkHttpClient()),
                http = OkHttpClient()
            )
            val dsRes = dsOrch.testConnection(Provider.DEEPSEEK, "sk-ds", runLiveChatPing = true)
            assertFalse("HTTP 402 must NEVER be reported ok", dsRes.ok)
            assertEquals(StageState.PASSED, dsRes.catalog.state)
            assertEquals(StageState.NO_BALANCE, dsRes.chat.state)
            assertEquals(402, dsRes.chat.httpCode)

            // Groq: /models 200 OK, chat returns HTTP 429 Rate Limit -> MUST NOT BE OK!
            server.enqueue(MockResponse().setResponseCode(200).setBody("""{"data":[{"id":"llama-3.3-70b-versatile"}]}"""))
            server.enqueue(MockResponse().setResponseCode(429).setBody("""{"error":{"message":"Rate limit exceeded"}}"""))
            val groqOrch = AIOrchestrator(
                keyProvider = { "gsk-test" },
                baseUrlOverrides = mapOf(Provider.GROQ to baseUrl),
                catalog = ModelCatalog(OkHttpClient()),
                http = OkHttpClient()
            )
            val gRes = groqOrch.testConnection(Provider.GROQ, "gsk-test", runLiveChatPing = true, runLiveAsrTest = false)
            assertFalse("HTTP 429 must NEVER be reported ok", gRes.ok)
            assertEquals(StageState.RATE_LIMITED, gRes.chat.state)

            // Claude: /models 200 OK, messages returns HTTP 400 low credit -> MUST NOT BE OK!
            server.enqueue(MockResponse().setResponseCode(200).setBody("""{"data":[{"id":"claude-sonnet-4-5"}]}"""))
            server.enqueue(MockResponse().setResponseCode(400).setBody("""{"error":{"message":"Your credit balance is too low"}}"""))
            val clOrch = AIOrchestrator(
                keyProvider = { "sk-ant" },
                freeOnlyModeProvider = { false },
                paidAllowedProvider = { true },
                baseUrlOverrides = mapOf(Provider.CLAUDE to baseUrl),
                catalog = ModelCatalog(OkHttpClient()),
                http = OkHttpClient()
            )
            val clRes = clOrch.testConnection(Provider.CLAUDE, "sk-ant", runLiveChatPing = true)
            assertFalse("Claude HTTP 400 low credit must NEVER be ok", clRes.ok)
            assertEquals(StageState.FAILED, clRes.chat.state)
            assertTrue(clRes.chat.detail.contains("credit balance", ignoreCase = true))
        } finally {
            server.shutdown()
        }
    }

    // 6. Real WAV ASR Probe + Groq Whisper word timestamps
    @Test
    fun groqFourStageAsrWavProbeAndWordTimestampTranscriptionWork() {
        val server = MockWebServer()
        server.start()
        try {
            val baseUrl = server.url("/v1").toString().trimEnd('/')
            // 1) /models 2) chat 200 3) /audio/transcriptions 200
            server.enqueue(MockResponse().setResponseCode(200).setBody(
                """{"data":[{"id":"llama-3.3-70b-versatile"},{"id":"whisper-large-v3-turbo"}]}"""
            ))
            server.enqueue(MockResponse().setResponseCode(200).setBody(
                """{"choices":[{"message":{"content":"OK"}}]}"""
            ))
            server.enqueue(MockResponse().setResponseCode(200).setBody(
                """{"text":"","language":"tr","segments":[]}"""
            ))

            val orch = AIOrchestrator(
                keyProvider = { if (it == Provider.GROQ) "gsk_test" else null },
                baseUrlOverrides = mapOf(Provider.GROQ to baseUrl),
                catalog = ModelCatalog(OkHttpClient()),
                http = OkHttpClient()
            )
            val probeRes = orch.testConnection(Provider.GROQ, "gsk_test", runLiveChatPing = true, runLiveAsrTest = true)
            assertTrue("All 4 stages passed so overall must be ok", probeRes.ok)
            assertEquals(StageState.PASSED, probeRes.catalog.state)
            assertEquals(StageState.PASSED, probeRes.chat.state)
            assertEquals(StageState.PASSED, probeRes.asr.state)

            // Verify generated WAV probe has valid RIFF/WAVE header
            val wav = AIOrchestrator.generateProbeWavBytes()
            assertEquals("RIFF", String(wav, 0, 4))
            assertEquals("WAVE", String(wav, 8, 4))
            assertTrue(wav.size > 10_000)

            // Real chunk transcription test
            server.enqueue(MockResponse().setResponseCode(200).setBody(
                """{
                    "language": "tr",
                    "words": [
                        {"word": "Merhaba", "start": 0.1, "end": 0.5},
                        {"word": "Türkiye,", "start": 0.55, "end": 1.1},
                        {"word": "güzel", "start": 1.15, "end": 1.5},
                        {"word": "günler.", "start": 1.55, "end": 2.0}
                    ]
                }"""
            ))
            val tmpAudio = File.createTempFile("ravnex_test_asr", ".m4a").apply { writeBytes(ByteArray(256)) }
            try {
                val tr = orch.transcribeSingleChunk(AudioChunk(tmpAudio, 5_000L, 2500L), "tr")
                assertEquals(Provider.GROQ, tr.provider)
                assertTrue(tr.cues.isNotEmpty())
                assertTrue("Offset 5000ms must be applied to chunk timestamps", tr.cues.first().startMs >= 5_000L)
                assertTrue(tr.cues.joinToString(" ") { it.text }.contains("Türkiye"))
            } finally {
                tmpAudio.delete()
            }
        } finally {
            server.shutdown()
        }
    }

    // 7. Full-video >30,000-char transcript partitioning (ZERO 24k-char cutoff!)
    @Test
    fun fullVideoTranscriptPartitioningCoversEntire60MinuteTimelineWithoutCutoff() {
        val cues = (0 until 600).map { i ->
            val start = i * 6_000L
            SubtitleCue(
                startMs = start,
                endMs = start + 5_500L,
                text = "Dakika ${i / 10} bölümünde konuşmacı önemli stratejik detayları ve çarpıcı örnekleri anlatıyor."
            )
        }
        val totalChars = cues.sumOf { it.text.length + 20 }
        assertTrue("Fixture must exceed old 24,000-char limit ($totalChars)", totalChars > 55_000)

        val windows = HighlightSelectionMath.partitionFullTranscript(cues)
        assertTrue("Long transcript must split into multiple windows", windows.size >= 8)
        assertEquals(0L, windows.first().startMs)
        assertEquals(cues.last().endMs, windows.last().endMs)
        // Verify tail of the 60-minute video is included in the last window!
        assertTrue(windows.last().formattedText.contains("Dakika 59"))
    }

    // 8. Variable durations (NOT locked to 60s), 30-60s range, excluded previous ranges & short source guard!
    @Test
    fun highlightSelectionProducesVariableDurationsRespectsExclusionsAndGuardsShortSource() {
        val durationMs = 240_000L // 4 minutes
        val windowMs = 250
        val rms = FloatArray((durationMs / windowMs).toInt()) { i ->
            when {
                i in 40..150 -> 0.88f
                i in 260..420 -> 0.92f
                i in 520..680 -> 0.85f
                i in 760..920 -> 0.90f
                else -> 0.10f
            }
        }
        val pauses = (10_000L..230_000L step 15_000L).toList()

        // First generation (30-60s)
        val pass1 = HighlightSelectionMath.selectOfflineHighlights(
            durationMs = durationMs,
            minSec = 30,
            maxSec = 60,
            requestedCount = 3,
            rmsEnvelope = rms,
            windowMs = windowMs,
            pauseTimestampsMs = pauses,
            sceneCutTimestampsMs = emptyList()
        )
        assertEquals(3, pass1.size)
        pass1.forEach { seg ->
            val dur = seg.endMs - seg.startMs
            assertTrue("Duration $dur must be within 30s..60s", dur in 29_500L..60_500L)
            assertTrue("Must explicitly disclose NOT AI", seg.source.contains("AI Değil"))
        }

        // Second generation excluding Pass 1 ranges must pick genuinely distinct segment(s)!
        val excluded = pass1.map { it.startMs to it.endMs }
        val pass2 = HighlightSelectionMath.selectOfflineHighlights(
            durationMs = durationMs,
            minSec = 20,
            maxSec = 45,
            requestedCount = 2,
            rmsEnvelope = rms,
            windowMs = windowMs,
            pauseTimestampsMs = pauses,
            sceneCutTimestampsMs = emptyList(),
            excludedRanges = excluded
        )
        assertTrue("Re-generation should find at least 1 fresh non-overlapping clip", pass2.isNotEmpty())
        for (seg in pass2) {
            assertFalse(
                "New clip [${seg.startMs}..${seg.endMs}] must not heavily overlap pass1",
                HighlightSelectionMath.overlapsAny(seg.startMs, seg.endMs, excluded, 0.45f)
            )
        }

        // Short 17-second source (like user accidentally re-selecting an exported clip):
        // must NEVER force 3 broken 3-second clips!
        val short17s = HighlightSelectionMath.selectOfflineHighlights(
            durationMs = 17_000L,
            minSec = 10,
            maxSec = 60,
            requestedCount = 3,
            rmsEnvelope = FloatArray(68) { 0.8f },
            windowMs = 250,
            pauseTimestampsMs = emptyList(),
            sceneCutTimestampsMs = emptyList()
        )
        assertEquals("17s source with 10s min must yield only 1 honest clip, never 3 broken clips", 1, short17s.size)
        assertTrue("Clip duration must be >= 10s", (short17s[0].endMs - short17s[0].startMs) >= 10_000L)
    }

    // 9. V2 Pixel-Width Wrapping (NO early char-count wrap!), maxLines = 2 & Independent Per-Line Centering!
    @Test
    fun subtitlePixelWidthWrappingAvoidsEarlyBreakAndCentersEveryLineIndependently() {
        val measure: (String) -> Float = { s ->
            s.sumOf { ch -> if (ch in "iİılt.,! ") 16 else 30 }.toFloat()
        }
        val shortSentence = "İyi fikir ama ilk denemede dikkatli ol!"
        // Narrow Turkish glyphs ('i','İ','ı','l','t') fit comfortably in 928px -> must stay 1 SINGLE line!
        val oneLine = SubtitleLayoutMath.wrapByPixelWidth(shortSentence, maxPixelWidth = 928f, maxLines = 2, measureWidth = measure)
        assertEquals("Short sentence fitting safe pixel width must NOT break early", 1, oneLine.size)

        val twoLineText = "Çok kısa giriş ve ardından oldukça uzun Türkçe ikinci satır ile birlikte"
        val wrapped = SubtitleLayoutMath.wrapByPixelWidth(twoLineText, maxPixelWidth = 928f, maxLines = 2, measureWidth = measure)
        assertEquals("Should balance into max 2 lines", 2, wrapped.size)
        assertEquals(twoLineText, wrapped.joinToString(" "))

        val measured = SubtitleLayoutMath.computeCenteredLines(
            primaryLines = wrapped,
            secondaryLines = listOf("Balanced English translation"),
            canvasWidth = 1080f,
            canvasHeight = 1920f,
            position = SubtitlePosition.BOTTOM,
            lineHeight = 76f,
            ascent = -52f,
            descent = 14f
        ) { line, isSec -> measure(line) * if (isSec) 0.8f else 1f }

        for ((idx, line) in measured.withIndex()) {
            val visualCenter = line.x + line.lineWidth / 2f
            assertEquals("Line #$idx must be independently centered at 540px", 540f, visualCenter, 0.01f)
        }
    }

    // 10. Non-Overlapping Cue Enforcement prevents stacked/colliding captions
    @Test
    fun enforceNonOverlappingEliminatesCaptionCollisionsAndHallucinations() {
        val colliding = listOf(
            SubtitleCue(startMs = 1000L, endMs = 4500L, text = "İlk altyazı satırı"),
            SubtitleCue(startMs = 2500L, endMs = 6000L, text = "İkinci çakışan satır"),
            SubtitleCue(startMs = 5500L, endMs = 8000L, text = "Üçüncü çakışan satır")
        )
        val clean = SubtitleParser.enforceNonOverlapping(colliding)
        assertEquals(3, clean.size)
        for (i in 1 until clean.size) {
            assertTrue(
                "Cue ${i - 1} end (${clean[i - 1].endMs}) must be <= cue $i start (${clean[i].startMs})",
                clean[i - 1].endMs <= clean[i].startMs
            )
        }

        val raw = listOf(
            SubtitleCue(startMs = 0, endMs = 1500, text = "Altyazı M.K."),
            SubtitleCue(startMs = 1500, endMs = 3000, text = "Gerçek Türkçe konuşma"),
            SubtitleCue(startMs = 3000, endMs = 4500, text = "Abone olmayı unutmayın")
        )
        val filtered = SubtitleParser.filterHallucinations(raw)
        assertEquals(1, filtered.size)
        assertEquals("Gerçek Türkçe konuşma", filtered[0].text)
    }

    // 11. Smart Crop V2: Active speaker lip-motion selection & auto-layout (SPLIT_SCREEN / GAMING_FACECAM)
    @Test
    fun smartCropV2DetectsActiveSpeakerByLipMotionAndAutoSelectsSplitScreenOrFacecam() {
        val leftSilent = DetectedFaceSample(normX = 0.25f, normY = 0.42f, normW = 0.16f, normH = 0.28f, lipApertureNorm = 0.01f)
        val rightTalking = DetectedFaceSample(normX = 0.75f, normY = 0.42f, normW = 0.15f, normH = 0.27f, lipApertureNorm = 0.09f)
        val prevLips = mapOf(1 to 0.01f, 3 to 0.01f)

        val active = CropTrackMath.selectActiveSpeaker(listOf(leftSilent, rightTalking), prevLips, prevPrimaryX = 0.25f)
        assertEquals("Speaker with active lip movement must win", 0.75f, active!!.normX, 0.01f)

        // Dual speaker podcast frames -> SPLIT_SCREEN
        val dualFrames = List(10) { listOf(leftSilent, rightTalking) }
        val (dualMode, _) = CropTrackMath.resolveAutoLayout(dualFrames, motionFrameRatio = 0.3f)
        assertEquals(CropMode.SPLIT_SCREEN, dualMode)

        // Corner small webcam + high motion gameplay -> GAMING_FACECAM
        val cornerCam = DetectedFaceSample(normX = 0.85f, normY = 0.20f, normW = 0.12f, normH = 0.18f)
        val gameFrames = List(10) { listOf(cornerCam) }
        val (gameMode, _) = CropTrackMath.resolveAutoLayout(gameFrames, motionFrameRatio = 0.7f)
        assertEquals(CropMode.GAMING_FACECAM, gameMode)

        // Smooth track interpolates both primary and secondary points cleanly
        val raw = listOf(
            RawFrameFocus(0L, 0.25f, 0.40f, 1f, false, secondaryX = 0.75f, secondaryY = 0.40f),
            RawFrameFocus(1000L, 0.30f, 0.42f, 1f, false, secondaryX = 0.78f, secondaryY = 0.41f)
        )
        val track = CropTrackMath.smoothTrack(raw)
        val mid = CropTrackMath.evaluateAt(track, 500L)
        assertTrue(mid.centerX in 0.25f..0.30f)
        assertTrue(mid.secondaryX in 0.75f..0.78f)
    }

    // 12. SEO Batch Parser + Honest Local Fallback + JobHistoryStore Roundtrip + V1 Compatibility Invariants
    @Test
    fun seoGeneratorAndJobHistoryStoreAndCompatibilityInvariantsHold() {
        val sampleClip = ClipCandidate(
            id = "clip-seo-1",
            jobId = "job-123",
            sourceFingerprint = "fp_video_1",
            sourceDisplayName = "podcast.mp4",
            index = 1,
            title = "Yapay Zeka ile Hızlı Kurgu",
            startMs = 10_000L,
            endMs = 42_000L,
            score = 88f,
            reason = "Güçlü kanca ve net anlatım",
            selectionSource = "AI: Gemini",
            cropMode = CropMode.SMART_AUTO,
            resolvedCropMode = CropMode.SPLIT_SCREEN,
            status = ClipStatus.READY,
            subtitles = listOf(
                SubtitleCue(startMs = 0L, endMs = 3000L, text = "Yapay zeka video kurgusunu dakikalar içinde hızlandırır.")
            )
        )

        val localSeo = SeoGenerator.buildLocalFallback(sampleClip, TargetPlatform.YOUTUBE_SHORTS)
        assertTrue(localSeo.primaryTitle.isNotBlank())
        assertEquals(3, localSeo.alternativeTitles.size)
        assertTrue(localSeo.hashtags.any { it.equals("#Shorts", ignoreCase = true) })
        assertTrue("Retention MUST disclose estimate", localSeo.estimatedRetentionLabel.contains("tahmini", ignoreCase = true))
        assertTrue("Local SEO must disclose NOT AI", localSeo.generatedBy.contains("AI Değil"))

        val aiJson = """
            [{"id":"clip-seo-1","primaryTitle":"Kurgu Süresini Kısaltan Yöntem","alternativeTitles":["A1","A2","A3"],
              "description":"Gerçek anlatım özeti","keywords":["kurgu","video"],"hashtags":["Shorts","kurgu"],
              "youtubeTags":["kurgu","shorts"],"coverHeadline":"HIZLI KURGU","summary":"Özet",
              "targetAudience":"İçerik üreticileri","hookSuggestion":"İlk 2 sn başlık","retentionEstimate":"Yüksek"}]
        """.trimIndent()
        val parsedMap = SeoGenerator.parseSeoBatchJson(aiJson, listOf(sampleClip), TargetPlatform.YOUTUBE_SHORTS, "AI: Gemini")
        val parsed = parsedMap["clip-seo-1"]!!
        assertEquals("Kurgu Süresini Kısaltan Yöntem", parsed.primaryTitle)
        assertTrue(parsed.hashtags.all { it.startsWith("#") })
        assertTrue("AI retention must enforce transparent estimate suffix", parsed.estimatedRetentionLabel.contains("tahmini"))

        // JobHistoryStore JSON serialization roundtrip
        val record = JobRecord(
            jobId = "job-123",
            createdAtMs = 1700000000000L,
            sourceFingerprint = "fp_video_1",
            sourceDisplayName = "podcast.mp4",
            sourceDurationMs = 180_000L,
            sourceResolution = "1920×1080",
            sourceFps = 30f,
            platform = TargetPlatform.YOUTUBE_SHORTS,
            clips = listOf(sampleClip.copy(seo = parsed)),
            completed = true
        )
        val json = JobHistoryStore.jobRecordToJson(record)
        val decoded = JobHistoryStore.jobRecordFromJson(json)
        assertEquals(record.jobId, decoded.jobId)
        assertEquals(record.sourceFingerprint, decoded.sourceFingerprint)
        assertEquals(1, decoded.clips.size)
        assertEquals(CropMode.SPLIT_SCREEN, decoded.clips[0].resolvedCropMode)
        assertEquals("Kurgu Süresini Kısaltan Yöntem", decoded.clips[0].seo?.primaryTitle)

        // V2 Product Spec & V1 Upgrade Compatibility Invariants
        assertEquals("V1 EncryptedSharedPreferences filename MUST be preserved", "ravnex_clip_keys_v2", ApiKeyStore.FILE_NAME)
        assertTrue("Must provide at least 12 subtitle presets", SubtitlePreset.entries.size >= 12)
        assertEquals("Must provide all 8 smart crop modes", 8, CropMode.entries.size)
        assertNotEquals(CropMode.SPLIT_SCREEN, CropMode.GAMING_FACECAM)
    }
}
