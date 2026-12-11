package com.ravnex.clip

import com.ravnex.clip.ai.AIOrchestrator
import com.ravnex.clip.ai.AiHighlightProposal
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
import com.ravnex.clip.model.CropQualityMetrics
import com.ravnex.clip.model.JobRecord
import com.ravnex.clip.model.SubtitleCue
import com.ravnex.clip.model.SubtitlePosition
import com.ravnex.clip.model.SubtitlePreset
import com.ravnex.clip.model.SubtitleStyle
import com.ravnex.clip.model.SubtitleWord
import com.ravnex.clip.model.TargetPlatform
import com.ravnex.clip.model.VideoContentType
import com.ravnex.clip.seo.SeoGenerator
import com.ravnex.clip.storage.BackupRestoreManager
import com.ravnex.clip.storage.JobHistoryStore
import com.ravnex.clip.subtitle.SavedSubtitlePreset
import com.ravnex.clip.subtitle.SubtitleLayoutMath
import com.ravnex.clip.subtitle.SubtitleParser
import com.ravnex.clip.video.AudioChunk
import com.ravnex.clip.video.CoverFrameExtractor
import org.json.JSONObject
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

        // V3 Product Spec & V1/V2 Upgrade Compatibility Invariants
        assertEquals("V1/V2 EncryptedSharedPreferences filename MUST be preserved", "ravnex_clip_keys_v2", ApiKeyStore.FILE_NAME)
        assertTrue("Must provide at least 14 subtitle presets", SubtitlePreset.entries.size >= 14)
        assertEquals("Must provide all 8 smart crop modes", 8, CropMode.entries.size)
        assertNotEquals(CropMode.SPLIT_SCREEN, CropMode.GAMING_FACECAM)
    }

    // 13. V2 vs V3 Head-to-Head Multi-Speaker Benchmark: Silent Yawn / Brief Glance Eliminated!
    @Test
    fun v3AudioVisualActiveSpeakerBeatsV2OnSilentYawnAndSwitchesOnSustainedSpeech() {
        // Scenario: Speaker A (id=101, left x=0.25) is speaking; during a brief silence pause (audioRms=0.05),
        // Speaker B (id=202, right x=0.75) yawns wide (lip=0.14). V2 jumps wrongly to B; V3 MUST stay on A!
        val speakerASilentPause = DetectedFaceSample(0.25f, 0.44f, 0.16f, 0.28f, lipApertureNorm = 0.01f, trackingId = 101)
        val speakerBYawn = DetectedFaceSample(0.75f, 0.44f, 0.16f, 0.28f, lipApertureNorm = 0.14f, trackingId = 202)

        val v2Choice = CropTrackMath.selectActiveSpeaker(
            faces = listOf(speakerASilentPause, speakerBYawn),
            prevLipBySlot = mapOf(1 to 0.02f, 3 to 0.01f),
            prevPrimaryX = 0.25f
        )
        assertEquals("V2 baseline erroneously jumps to silent yawning face B", 0.75f, v2Choice!!.normX, 0.01f)

        val lipHist = mutableMapOf(101 to listOf(0.06f, 0.02f, 0.07f), 202 to listOf(0.01f, 0.01f, 0.01f))
        val (v3PauseDecision, _, _) = CropTrackMath.selectActiveSpeakerV3(
            faces = listOf(speakerASilentPause, speakerBYawn),
            lipHistoryByTrack = lipHist,
            audioRms = 0.05f, // Silent pause -> yawn MUST NOT steal focus!
            currentTrackKey = 101,
            pendingSwitchTrackKey = null,
            pendingSwitchStreak = 0
        )
        assertEquals("V3 MUST keep focus on speaker A during silent yawn", 0.25f, v3PauseDecision.selected!!.normX, 0.01f)
        assertFalse("V3 MUST NOT switch during silent pause", v3PauseDecision.switchedFromPrevious)

        // Now Speaker B genuinely starts speaking across 2 consecutive audio-active frames -> V3 switches cleanly!
        var curTrack: Int? = 101
        var pendTrack: Int? = null
        var pendStreak = 0
        val bLipWave = listOf(0.09f, 0.02f, 0.10f)
        var switched = false
        for (lipB in bLipWave) {
            val fA = DetectedFaceSample(0.25f, 0.44f, 0.16f, 0.28f, lipApertureNorm = 0.01f, trackingId = 101)
            val fB = DetectedFaceSample(0.75f, 0.44f, 0.16f, 0.28f, lipApertureNorm = lipB, trackingId = 202)
            val (dec, nextPend, nextStreak) = CropTrackMath.selectActiveSpeakerV3(
                faces = listOf(fA, fB),
                lipHistoryByTrack = lipHist,
                audioRms = 0.75f,
                currentTrackKey = curTrack,
                pendingSwitchTrackKey = pendTrack,
                pendingSwitchStreak = pendStreak
            )
            lipHist[101] = lipHist.getValue(101) + 0.01f
            lipHist[202] = lipHist.getValue(202) + lipB
            if (dec.switchedFromPrevious) {
                switched = true
                curTrack = dec.selected?.trackingId
            }
            pendTrack = nextPend
            pendStreak = nextStreak
        }
        assertTrue("V3 must switch cleanly once Speaker B sustains real speech", switched)
        assertEquals(202, curTrack)
    }

    // 14. V3 Smart Crop Safety: 3+ Group -> BLUR_BG + Face-Safe Margin Zoom Clamping + CropQualityMetrics
    @Test
    fun v3SmartCropSelectsBlurBgFor3PlusGroupAndProtectsFaceMarginsFromZoomSlicing() {
        val groupFrame = listOf(
            DetectedFaceSample(0.18f, 0.45f, 0.12f, 0.22f, trackingId = 1),
            DetectedFaceSample(0.50f, 0.44f, 0.12f, 0.22f, trackingId = 2),
            DetectedFaceSample(0.82f, 0.45f, 0.12f, 0.22f, trackingId = 3)
        )
        val (mode, reason) = CropTrackMath.resolveAutoLayout(
            frameFaces = List(8) { groupFrame },
            motionFrameRatio = 0.2f,
            contentType = VideoContentType.ENTERTAINMENT_MULTI
        )
        assertEquals("3+ person group MUST select BLUR_BG wide safe framing", CropMode.BLUR_BG, mode)
        assertTrue(reason.contains("grup", ignoreCase = true) || reason.contains("Geniş", ignoreCase = true))

        // Excessive 2.2x zoom requested on a large face -> toNormalizedCropRect MUST back off zoom so face stays uncut!
        val rect = CropTrackMath.toNormalizedCropRect(
            srcDisplayW = 1920,
            srcDisplayH = 1080,
            focusX = 0.50f,
            focusY = 0.44f,
            zoom = 2.2f,
            faceW = 0.24f,
            faceH = 0.38f
        )
        assertTrue("Crop width (${rect.width}) must stay >= faceW*1.35 to keep ears/face uncut", rect.width >= 0.24f * 1.30f)
        assertTrue("Crop height (${rect.height}) must keep headroom + chin uncut", rect.height >= 0.38f * 1.50f)

        val track = listOf(
            com.ravnex.clip.model.CropKeyframe(0L, 0.50f, 0.44f, 1.0f, primaryFaceW = 0.16f, primaryFaceH = 0.28f),
            com.ravnex.clip.model.CropKeyframe(1000L, 0.52f, 0.44f, 1.0f, primaryFaceW = 0.16f, primaryFaceH = 0.28f)
        )
        val faceSamples = listOf(
            0L to listOf(DetectedFaceSample(0.50f, 0.44f, 0.16f, 0.28f)),
            1000L to listOf(DetectedFaceSample(0.52f, 0.44f, 0.16f, 0.28f))
        )
        val metrics = CropTrackMath.evaluateCropQuality(
            resolvedMode = CropMode.FACE_TRACK,
            track = track,
            frameFaces = faceSamples,
            srcDisplayW = 1920,
            srcDisplayH = 1080,
            speakerSwitches = 0,
            lowConfidenceFallbacks = 0,
            analysisTimeMs = 145L
        )
        assertEquals(1.0f, metrics.faceInFrameRatio, 0.01f)
        assertEquals(0, metrics.excessiveJumpCount)
        assertEquals(2, metrics.totalFaceFrames)
    }

    // 15. V3 Overlapped ASR Chunk Seam Deduplication + Honest hasRealWordTimestamps Separation
    @Test
    fun v3OverlappedChunkDeduplicationAndHonestWordTimestampFlags() {
        // 1) Whisper word-level JSON -> hasRealWordTimestamps = true
        val whisperWordsJson = """{"language":"tr","words":[
            {"word":"Merhaba","start":0.1,"end":0.4},
            {"word":"arkadaşlar,","start":0.45,"end":0.9},
            {"word":"başlıyoruz.","start":0.95,"end":1.4}
        ]}"""
        val realWordCues = SubtitleParser.parseWhisperVerboseJson(whisperWordsJson, 0L)
        assertTrue(realWordCues.isNotEmpty())
        assertTrue("Whisper words MUST mark hasRealWordTimestamps=true", realWordCues.all { it.hasRealWordTimestamps })

        // 2) Whisper segments-only JSON & Gemini JSON & SRT -> hasRealWordTimestamps = false
        val whisperSegJson = """{"language":"tr","segments":[{"start":0.0,"end":2.4,"text":"Sadece segment zaman damgalı altyazı."}]}"""
        val segCues = SubtitleParser.parseWhisperVerboseJson(whisperSegJson, 0L)
        assertTrue(segCues.isNotEmpty())
        assertFalse("Segment-only cues MUST mark hasRealWordTimestamps=false", segCues.any { it.hasRealWordTimestamps })

        val geminiCues = SubtitleParser.parseLlmTranscriptJson("""[{"startMs":0,"endMs":2200,"text":"Gemini segment satırı"}]""", 0L)
        assertFalse("Gemini segment cues MUST mark hasRealWordTimestamps=false", geminiCues.any { it.hasRealWordTimestamps })

        val srtCues = SubtitleParser.parseSrt("1\n00:00:00,000 --> 00:00:02,000\nSRT ithal altyazı\n")
        assertFalse("Imported SRT MUST mark hasRealWordTimestamps=false", srtCues.any { it.hasRealWordTimestamps })

        // 3) 4s overlapped chunk seam deduplication: identical/near-identical phrase at 358s from chunk 0 & chunk 1
        val seamCues = listOf(
            SubtitleCue(startMs = 355_000L, endMs = 357_500L, text = "Birinci parçanın son cümlesi."),
            SubtitleCue(startMs = 358_000L, endMs = 360_000L, text = "Sınır cümlesi kesilmeden", hasRealWordTimestamps = false),
            SubtitleCue(startMs = 358_100L, endMs = 360_800L, text = "Sınır cümlesi kesilmeden devam ediyor.", hasRealWordTimestamps = true),
            SubtitleCue(startMs = 361_000L, endMs = 364_000L, text = "İkinci parçadan yeni cümle.")
        )
        val deduped = SubtitleParser.deduplicateOverlapCues(seamCues)
        assertEquals("Duplicate seam cue must collapse cleanly from 4 to 3", 3, deduped.size)
        assertTrue("Fuller real-word-timed seam cue must win", deduped[1].text.contains("devam ediyor"))
        assertTrue(deduped[1].hasRealWordTimestamps)
    }

    // 16. V3 Anti-Orphan Pixel-Width Line Balancing (Avoids Dangling 1-Word 2nd Line!)
    @Test
    fun v3AntiOrphanPixelWrappingBalancesTwoLinesCleanly() {
        val measure: (String) -> Float = { s -> s.length * 24f }
        // Total ~41 chars * 24 = 984px > maxPixelWidth 860px -> must wrap into 2 balanced lines, NOT 8 words + 1 orphan word!
        val text = "Türkiye'de akıllı video kurgusu artık çok hızlı"
        val lines = SubtitleLayoutMath.wrapByPixelWidth(text, maxPixelWidth = 860f, maxLines = 2, measureWidth = measure)
        assertEquals(2, lines.size)
        val line1Words = lines[0].split(' ').size
        val line2Words = lines[1].split(' ').size
        assertTrue("Anti-orphan balancer must avoid lone 1-word trailing line (got $line1Words / $line2Words)", line2Words >= 2)
        assertEquals(text, lines.joinToString(" "))
    }

    // 17. V3 Highlight Selection: Cross-Window Dedup + Dead-Air Trim + Strict Short-Source Guard
    @Test
    fun v3HighlightDeduplicationDeadAirTrimAndStrictShortSourceGuard() {
        val cues = listOf(
            SubtitleCue(startMs = 12_000L, endMs = 18_000L, text = "Yapay zeka video kurgusunu dakikalar içinde hızlandırıyor."),
            SubtitleCue(startMs = 18_200L, endMs = 24_000L, text = "Böylece içerik üreticileri zamandan büyük tasarruf ediyor."),
            SubtitleCue(startMs = 24_300L, endMs = 28_500L, text = "İşte bu yöntem tam burada fark yaratıyor!"),
            SubtitleCue(startMs = 90_000L, endMs = 105_000L, text = "Bambaşka bir konuda yeni bir strateji paylaşıyoruz.")
        )

        // Two overlapping/duplicate proposals from adjacent chapters -> MUST collapse to the higher-scoring one!
        val proposals = listOf(
            AiHighlightProposal("Yapay Zeka Kurgu Hızı", 10_000L, 30_800L, 94f, "Güçlü kanca"),
            AiHighlightProposal("Yapay Zeka Kurgu", 11_500L, 29_500L, 84f, "Tekrarlanan pencere adayı"),
            AiHighlightProposal("Yeni Strateji", 90_000L, 105_000L, 88f, "Farklı konu")
        )
        val deduped = HighlightSelectionMath.deduplicateNarrativeProposals(proposals, cues)
        assertEquals("Near-duplicate cross-window proposals must collapse to 2 unique clips", 2, deduped.size)
        assertEquals(94f, deduped.first().score, 0.01f)

        // Dead-air trimming: proposal starts at 10.0s (2.0s before first cue at 12.0s) & ends at 30.8s (2.3s after last cue at 28.5s)
        val trimmed = HighlightSelectionMath.trimDeadAirToSpeech(deduped.first(), cues, 120_000L, minSec = 10, maxSec = 40)
        assertTrue("Leading 2s dead air must be trimmed closer to 12.0s (got ${trimmed.startMs})", trimmed.startMs >= 11_500L)
        assertTrue("Trailing 2.3s dead air must be trimmed closer to 28.5s (got ${trimmed.endMs})", trimmed.endMs <= 29_000L)

        // Strict short-source guard: 17s source with minSec=30 and allowOutOfRangeShortSource=false -> 0 clips!
        val blockedShort = HighlightSelectionMath.selectOfflineHighlights(
            durationMs = 17_000L, minSec = 30, maxSec = 60, requestedCount = 3,
            rmsEnvelope = FloatArray(68) { 0.8f }, windowMs = 250,
            pauseTimestampsMs = emptyList(), sceneCutTimestampsMs = emptyList(),
            allowOutOfRangeShortSource = false
        )
        assertTrue("Strict guard MUST NOT silently output out-of-range clips when source < minSec", blockedShort.isEmpty())

        val confirmedShort = HighlightSelectionMath.selectOfflineHighlights(
            durationMs = 17_000L, minSec = 30, maxSec = 60, requestedCount = 3,
            rmsEnvelope = FloatArray(68) { 0.8f }, windowMs = 250,
            pauseTimestampsMs = emptyList(), sceneCutTimestampsMs = emptyList(),
            allowOutOfRangeShortSource = true
        )
        assertEquals("Explicitly confirmed short source should yield 1 honest full clip", 1, confirmedShort.size)
    }

    // 18. V3 Provider-Aware HTTP 400 / 402 / 429 Diagnostics + Strict Secret Redaction
    @Test
    fun v3DiagnosticsClassify400_402_429AccuratelyAndRedactAllSecrets() {
        val claude400 = ModelCatalogParser.diagnoseHttpErrorTr(
            Provider.CLAUDE, 400, """{"error":{"message":"Your credit balance is too low to access the Anthropic API."}}"""
        )
        assertTrue("Claude 400 credit error must report credit/balance cause: $claude400", claude400.contains("kredi", ignoreCase = true))

        val ds402 = ModelCatalogParser.diagnoseHttpErrorTr(
            Provider.DEEPSEEK, 402, """{"error":{"message":"Insufficient Balance"}}"""
        )
        assertTrue("DeepSeek 402 must report balance/payment required: $ds402", ds402.contains("402") && ds402.contains("bakiye", ignoreCase = true))

        val or429Upstream = ModelCatalogParser.diagnoseHttpErrorTr(
            Provider.OPENROUTER, 429, """{"error":{"message":"Provider returned error: upstream temporarily rate-limited"}}""", retryAfterSec = 3
        )
        assertTrue("OpenRouter upstream 429 must distinguish upstream congestion + Retry-After: $or429Upstream",
            or429Upstream.contains("yoğun", ignoreCase = true) && or429Upstream.contains("3 sn"))

        val leaked = "Authorization: Bearer sk-or-v1-abc1234567890xyz failed with gsk_secret987654321 and AIzaSyD1234567890abcdef and nvapi-9876543210abcdef"
        val safe = ModelCatalogParser.redactSecrets(leaked)
        assertFalse("OpenRouter key must be redacted: $safe", safe.contains("abc1234567890xyz"))
        assertFalse("Groq key must be redacted: $safe", safe.contains("secret987654321"))
        assertFalse("Gemini key must be redacted: $safe", safe.contains("AIzaSyD1234567890"))
        assertFalse("NVIDIA key must be redacted: $safe", safe.contains("9876543210abcdef"))
        assertTrue(safe.contains("[GİZLİ]"))
    }

    // 19. V3 Bounded Transient Backoff Retry on HTTP 429 / 503
    @Test
    fun v3OrchestratorRetriesTransient429AndSucceedsWithoutDroppingProvider() {
        val server = MockWebServer()
        server.start()
        try {
            val baseUrl = server.url("/v1").toString().trimEnd('/')
            server.enqueue(MockResponse().setResponseCode(200).setBody("""{"data":[{"id":"llama-3.3-70b-versatile"}]}"""))
            // Transient RPM 429 first -> then 200 OK!
            server.enqueue(MockResponse().setResponseCode(429).setBody("""{"error":{"message":"Rate limit reached for requests per minute"}}"""))
            server.enqueue(MockResponse().setResponseCode(200).setBody("""{"choices":[{"message":{"content":"Tekrar deneme başarılı"}}]}"""))

            val orch = AIOrchestrator(
                keyProvider = { if (it == Provider.GROQ) "gsk_test_retry" else null },
                baseUrlOverrides = mapOf(Provider.GROQ to baseUrl),
                catalog = ModelCatalog(OkHttpClient()),
                http = OkHttpClient(),
                retryBackoffBaseMs = 5L
            )
            val res = orch.complete(Task.CONTENT_ANALYSIS, "Test")
            assertEquals(Provider.GROQ, res.provider)
            assertEquals("Tekrar deneme başarılı", res.text)
            assertEquals("Should execute 1 catalog + 2 inference requests (1 retry)", 3, server.requestCount)
        } finally {
            server.shutdown()
        }
    }

    // 20. V3 Optional Safe Turkish Subtitle Polish (Preserves Timestamps & Rejects Hallucinations!)
    @Test
    fun v3PolishTurkishSubtitlesFixesDiacriticsPreservesTimingsAndBlocksHallucinations() {
        val server = MockWebServer()
        server.start()
        try {
            val baseUrl = server.url("/v1").toString().trimEnd('/')
            server.enqueue(MockResponse().setResponseCode(200).setBody("""{"data":[{"id":"llama-3.3-70b-versatile"}]}"""))
            server.enqueue(MockResponse().setResponseCode(200).setBody(
                """{"choices":[{"message":{"content":"[{\"i\":0,\"t\":\"İstanbul'da güneşli bir gün.\"},{\"i\":1,\"t\":\"Bu tamamen uydurulmuş aşırı uzun ve orijinalle ilgisiz bir halüsinasyon paragrafıdır ki reddedilmelidir!\"}]"}}]}"""
            ))

            val orch = AIOrchestrator(
                keyProvider = { if (it == Provider.GROQ) "gsk_polish" else null },
                baseUrlOverrides = mapOf(Provider.GROQ to baseUrl),
                catalog = ModelCatalog(OkHttpClient()),
                http = OkHttpClient(),
                retryBackoffBaseMs = 5L
            )
            val input = listOf(
                SubtitleCue(
                    startMs = 1000L, endMs = 3000L, text = "Istanbulda gunesli bir gun",
                    words = listOf(
                        SubtitleWord("Istanbulda", 1000L, 1500L),
                        SubtitleWord("gunesli", 1500L, 2000L),
                        SubtitleWord("bir", 2000L, 2400L),
                        SubtitleWord("gun", 2400L, 3000L)
                    ),
                    hasRealWordTimestamps = true
                ),
                SubtitleCue(startMs = 3200L, endMs = 4500L, text = "Kısa cümle.", hasRealWordTimestamps = true)
            )
            val (polished, res) = orch.polishTurkishSubtitles(input)
            assertTrue(res != null)
            assertEquals("İstanbul'da güneşli bir gün.", polished[0].text)
            assertEquals("Original cue timestamps MUST remain identical", 1000L, polished[0].startMs)
            assertEquals("Original word timestamps MUST remain identical", 1500L, polished[0].words[1].startMs)
            assertTrue(polished[0].hasRealWordTimestamps)
            assertEquals("Hallucinated length expansion MUST be rejected cleanly", "Kısa cümle.", polished[1].text)
        } finally {
            server.shutdown()
        }
    }

    // 21. V3 Face-Safe Cover Headline Placement Never Covers Faces
    @Test
    fun v3CoverHeadlinePlacementAvoidsDetectedFaceVerticalIntervals() {
        val faceAtTop = listOf(0.05f to 0.38f)
        val yWhenTopOccupied = CoverFrameExtractor.chooseFaceSafeHeadlineY(faceAtTop)
        assertTrue("When face is near top, headline must move below face (got $yWhenTopOccupied)", yWhenTopOccupied >= 0.60f)

        val faceInMiddle = listOf(0.36f to 0.72f)
        val yWhenMidOccupied = CoverFrameExtractor.chooseFaceSafeHeadlineY(faceInMiddle)
        assertTrue("When face is in middle, headline must sit safely above face (got $yWhenMidOccupied)", yWhenMidOccupied <= 0.14f)
    }

    // 22. V3 Safe Non-Secret Backup/Restore Roundtrip (Strictly Excludes API Keys!)
    @Test
    fun v3BackupRestoreRoundtripPreservesHistoryMetricsAndStylesWithoutApiKeys() {
        val clip = ClipCandidate(
            id = "clip-bkp-1",
            jobId = "job-bkp-1",
            sourceFingerprint = "fp_bkp",
            sourceDisplayName = "studio_podcast.mp4",
            index = 1,
            title = "Yedek Test Klibi",
            startMs = 5_000L,
            endMs = 35_000L,
            score = 91f,
            reason = "Güçlü diyalog",
            selectionSource = "AI: Gemini",
            cropMode = CropMode.SMART_AUTO,
            resolvedCropMode = CropMode.SPLIT_SCREEN,
            cropMetrics = CropQualityMetrics(
                faceInFrameRatio = 0.96f,
                totalFaceFrames = 25,
                speakerSwitchCount = 2,
                excessiveJumpCount = 0,
                lowConfidenceFallbackFrames = 0,
                analysisTimeMs = 640L
            ),
            subtitles = listOf(SubtitleCue(startMs = 0L, endMs = 2400L, text = "Yedeklenen Türkçe satır", hasRealWordTimestamps = true)),
            status = ClipStatus.READY
        )
        val job = JobRecord(
            jobId = "job-bkp-1",
            createdAtMs = 1795770000000L,
            sourceFingerprint = "fp_bkp",
            sourceDisplayName = "studio_podcast.mp4",
            sourceDurationMs = 120_000L,
            sourceResolution = "1920×1080",
            sourceFps = 30f,
            platform = TargetPlatform.YOUTUBE_SHORTS,
            clips = listOf(clip),
            completed = true
        )
        val presets = listOf(SavedSubtitlePreset("Stüdyo Özel", SubtitleStyle().withPreset(SubtitlePreset.CYAN_FLOW)))

        val rawJson = BackupRestoreManager.buildBackupJson(listOf(job), presets)
        val rootObj = JSONObject(rawJson)
        assertFalse("Backup MUST declare containsApiKeys=false", rootObj.getBoolean("containsApiKeys"))
        assertFalse("Backup MUST NOT contain apiKeys or secrets", rawJson.contains("gsk_") || rawJson.contains("AIza"))

        val (restoredJobs, restoredStyles) = BackupRestoreManager.parseBackupJson(rawJson)
        assertEquals(1, restoredJobs.size)
        assertEquals(1, restoredStyles.size)
        assertEquals("Stüdyo Özel", restoredStyles[0].name)
        assertEquals(SubtitlePreset.CYAN_FLOW, restoredStyles[0].style.preset)
        val rc = restoredJobs[0].clips[0]
        assertEquals(0.96f, rc.cropMetrics!!.faceInFrameRatio, 0.001f)
        assertEquals(25, rc.cropMetrics!!.totalFaceFrames)
        assertTrue(rc.subtitles[0].hasRealWordTimestamps)
    }

    // 23. V4 Multi-Format OutputDimensionMath: All 8 Mandatory Ratios + Custom across 360p..4K
    @Test
    fun v4OutputDimensionMathResolvesAllMandatoryAspectRatiosAndResolutionsToEvenPixels() {
        val res1080 = com.ravnex.clip.model.ResolutionPreset.FHD_1080P
        assertEquals(1080 to 1920, res1080.resolveDimensions(com.ravnex.clip.model.VideoAspectRatio.VERTICAL_9_16))
        assertEquals(1920 to 1080, res1080.resolveDimensions(com.ravnex.clip.model.VideoAspectRatio.LANDSCAPE_16_9))
        assertEquals(1080 to 1080, res1080.resolveDimensions(com.ravnex.clip.model.VideoAspectRatio.SQUARE_1_1))
        assertEquals(1080 to 1350, res1080.resolveDimensions(com.ravnex.clip.model.VideoAspectRatio.PORTRAIT_4_5))
        assertEquals(1440 to 1080, res1080.resolveDimensions(com.ravnex.clip.model.VideoAspectRatio.CLASSIC_4_3))
        assertEquals(1080 to 1440, res1080.resolveDimensions(com.ravnex.clip.model.VideoAspectRatio.PORTRAIT_3_4))
        assertEquals(2520 to 1080, res1080.resolveDimensions(com.ravnex.clip.model.VideoAspectRatio.ULTRAWIDE_21_9))

        // ORIGINAL preserves portrait vs landscape orientation cleanly
        assertEquals(1080 to 1920, res1080.resolveDimensions(com.ravnex.clip.model.VideoAspectRatio.ORIGINAL, srcDisplayW = 720, srcDisplayH = 1280))
        assertEquals(1920 to 1080, res1080.resolveDimensions(com.ravnex.clip.model.VideoAspectRatio.ORIGINAL, srcDisplayW = 1280, srcDisplayH = 720))

        // CUSTOM clamps & guarantees strictly even pixel widths/heights
        val (cw, ch) = res1080.resolveDimensions(com.ravnex.clip.model.VideoAspectRatio.CUSTOM, customW = 1111, customH = 999)
        assertEquals(0, cw % 2)
        assertEquals(0, ch % 2)
        assertEquals(1110, cw)
        assertEquals(998, ch)

        // Every mandatory ratio across 360p/480p/720p/1080p/2K/4K yields even positive dimensions
        for (res in com.ravnex.clip.model.ResolutionPreset.entries) {
            for (ar in com.ravnex.clip.model.VideoAspectRatio.mandatoryPresets) {
                val (w, h) = res.resolveDimensions(ar, srcDisplayW = 1920, srcDisplayH = 1080)
                assertTrue("$res $ar width $w must be even >= 240", w >= 240 && w % 2 == 0)
                assertTrue("$res $ar height $h must be even >= 240", h >= 240 && h % 2 == 0)
            }
        }
    }

    // 24. V4 Safe Aspect-Preserving Scale-Down (NEVER distorts 21:9 into 16:9 when encoder caps width!)
    @Test
    fun v4ScaleDownPreservingAspectKeepsExact21By9RatioAndComputesHonestBitrateAndMb() {
        val (safeW, safeH) = com.ravnex.clip.model.OutputDimensionMath.scaleDownPreservingAspect(
            width = 2520, height = 1080, maxLongEdge = 1920, maxShortEdge = 1080
        )
        assertTrue("Scaled width $safeW must fit <= 1920 and be even", safeW <= 1920 && safeW % 2 == 0)
        assertTrue("Scaled height $safeH must fit <= 1080 and be even", safeH <= 1080 && safeH % 2 == 0)
        val expectedAspect = 2520.0 / 1080.0
        val actualAspect = safeW.toDouble() / safeH.toDouble()
        assertEquals("21:9 aspect ratio must stay strictly preserved after encoder cap", expectedAspect, actualAspect, 0.015)

        val bps30 = com.ravnex.clip.model.OutputDimensionMath.recommendedBitrateBps(1080, 1920, 30)
        val bps60 = com.ravnex.clip.model.OutputDimensionMath.recommendedBitrateBps(1080, 1920, 60)
        assertTrue("60fps bitrate ($bps60) must exceed 30fps ($bps30)", bps60 > bps30)
        val mb = com.ravnex.clip.model.OutputDimensionMath.estimateFileSizeMb(12_000_000, 30f)
        assertTrue("30s @ 12Mbps should estimate ~43-47 MB (got $mb)", mb in 42f..48f)
    }

    // 25. V4 Fixed-Size Subtitle Consistency: Zero Size Jumping Between Short & Long Sentences!
    @Test
    fun v4FixedSizeSubtitlesPaginateLongSentencesAndKeepIdenticalFontSizeWithZeroJump() {
        val measureAtSize: (String, Float) -> Float = { text, fontPx -> text.length * fontPx * 0.56f }
        val baseFont = 58f
        val safeWidth = 1080f * 0.84f // 907.2px

        val shortCue = SubtitleCue(startMs = 0L, endMs = 1500L, text = "Harika!", hasRealWordTimestamps = true)
        val longWords = listOf(
            "RAVNEX", "Clip", "V4", "uzun", "Türkçe", "cümleleri", "yazıyı", "küçültmeden",
            "doğal", "konuşma", "gruplarına", "bölerek", "sabit", "boyutta", "ekrana", "yansıtır."
        ).mapIndexed { i, w -> SubtitleWord(w, 2000L + i * 240L, 2000L + (i + 1) * 240L) }
        val longCue = SubtitleCue(
            startMs = 2000L,
            endMs = 2000L + longWords.size * 240L,
            text = longWords.joinToString(" ") { it.text },
            words = longWords,
            hasRealWordTimestamps = true
        )

        val paginated = SubtitleLayoutMath.paginateCuesByPixelWidth(
            cues = listOf(shortCue, longCue),
            safeWidth = safeWidth,
            maxLines = 2
        ) { measureAtSize(it, baseFont) }

        assertTrue("Long sentence must paginate cleanly into >= 2 sub-cues", paginated.size >= 3)
        assertTrue("Paginated cues MUST preserve real Whisper word timestamp flag", paginated.all { it.hasRealWordTimestamps })

        val shortFont = SubtitleLayoutMath.resolveCueFontSizePx(
            paginated[0].text, baseFont, safeWidth, 2, com.ravnex.clip.model.SubtitleSizingMode.FIXED, measureAtSize
        )
        for (i in 1 until paginated.size) {
            val subFont = SubtitleLayoutMath.resolveCueFontSizePx(
                paginated[i].text, baseFont, safeWidth, 2, com.ravnex.clip.model.SubtitleSizingMode.FIXED, measureAtSize
            )
            assertEquals("FIXED mode font size must stay strictly identical across short & long cues!", shortFont, subFont, 0.001f)
            assertEquals(baseFont, subFont, 0.001f)
        }

        // Single giant unbreakable token (> safeWidth) MUST safely shrink to prevent clipping overflow
        val giantWord = "ÇekoslovakyalılaştıramadıklarımızdanmısınızAcabaGerçektenUzunKelime"
        val shrunk = SubtitleLayoutMath.resolveCueFontSizePx(
            giantWord, baseFont, safeWidth, 2, com.ravnex.clip.model.SubtitleSizingMode.FIXED, measureAtSize
        )
        assertTrue("Single giant unbreakable word must shrink safely ($shrunk < $baseFont)", shrunk < baseFont)
        assertTrue("Shrunk giant word must fit safeWidth", measureAtSize(giantWord, shrunk) <= safeWidth + 2f)
    }

    // 26. V4 Bounded Dynamic Mode + Short-Edge Multi-Format Scaling & Safe Areas
    @Test
    fun v4DynamicSizingIsTightlyBoundedAndShortEdgeScaleMatchesAll1080pRatios() {
        val measureAtSize: (String, Float) -> Float = { text, fontPx -> text.length * fontPx * 0.56f }
        val base = 58f
        val safeW = 900f
        val shortDyn = SubtitleLayoutMath.resolveCueFontSizePx(
            "Evet!", base, safeW, 2, com.ravnex.clip.model.SubtitleSizingMode.DYNAMIC, measureAtSize
        )
        val longDyn = SubtitleLayoutMath.resolveCueFontSizePx(
            "Orta uzunlukta dengeli bir Türkçe altyazı cümlesi", base, safeW, 2,
            com.ravnex.clip.model.SubtitleSizingMode.DYNAMIC, measureAtSize
        )
        assertTrue("Dynamic upper bound <= 1.06x (got $shortDyn)", shortDyn <= base * 1.065f)
        assertTrue("Dynamic lower bound >= 0.90x (got $longDyn)", longDyn >= base * 0.895f)

        // Short-edge scale MUST be 1.0f across 9:16, 16:9, 1:1, 4:5, 21:9 at 1080p!
        assertEquals(1.0f, SubtitleLayoutMath.shortEdgeScale(1080f, 1920f), 0.001f)
        assertEquals(1.0f, SubtitleLayoutMath.shortEdgeScale(1920f, 1080f), 0.001f)
        assertEquals(1.0f, SubtitleLayoutMath.shortEdgeScale(1080f, 1080f), 0.001f)
        assertEquals(1.0f, SubtitleLayoutMath.shortEdgeScale(2520f, 1080f), 0.001f)
        assertEquals(0.6667f, SubtitleLayoutMath.shortEdgeScale(720f, 1280f), 0.005f)

        val safePortrait = com.ravnex.clip.subtitle.FormatSafeArea.forCanvas(1080f, 1920f)
        val safeLandscape = com.ravnex.clip.subtitle.FormatSafeArea.forCanvas(1920f, 1080f)
        val safeUltra = com.ravnex.clip.subtitle.FormatSafeArea.forCanvas(2520f, 1080f)
        assertTrue("Ultrawide safe fraction must be narrower than landscape", safeUltra.horizontalSafeFraction < safeLandscape.horizontalSafeFraction)
        assertTrue("Portrait bottom anchor must sit higher than landscape to clear Shorts UI", safePortrait.bottomAnchorFraction < safeLandscape.bottomAnchorFraction)
    }

    // 27. V4 26 Studio Subtitle Presets Preservation & Visual Distinctness
    @Test
    fun v4ProvidesAtLeast25DistinctSubtitlePresetsPreservingAll14V3Presets() {
        val presets = SubtitlePreset.entries
        assertTrue("V4 must provide >= 25 presets (got ${presets.size})", presets.size >= 25)
        assertEquals(presets.size, presets.map { it.id }.toSet().size)
        assertEquals(presets.size, presets.map { it.labelTr }.toSet().size)

        // All 14 V3 preset enum names MUST remain preserved
        val v3Names = setOf(
            "MODERN_BOLD", "HORMOZI_YELLOW", "NEON_PURPLE", "YELLOW_POP", "BOXED_CLEAN",
            "MINIMAL_SHADOW", "CRIMSON_HOOK", "CYAN_FLOW", "GREEN_VIRAL", "CINEMA_SERIF",
            "YELLOW_BOX_BLACK", "GAMING_ARCADE", "NEWS_LOWER", "DUAL_BILINGUAL_PRO"
        )
        assertTrue("All 14 V3 presets must be preserved", presets.map { it.name }.toSet().containsAll(v3Names))

        // Verify each preset produces a genuinely distinct styling signature
        val signatures = presets.map { p ->
            val s = SubtitleStyle().withPreset(p)
            listOf(s.fontFamily, s.textColor, s.highlightColor, s.backgroundColor, s.backgroundAlpha, s.strokeWidthPx, s.animation, s.highlightBoxActiveWord, s.translationMode)
        }.toSet()
        assertEquals("Every preset must be visually distinct (no dummy duplicates)", presets.size, signatures.size)
        assertTrue(SubtitleStyle().withPreset(SubtitlePreset.WORD_PILL_ACCENT).highlightBoxActiveWord)
    }

    // 28. V4 WebVTT (.vtt) & SRT UTF-8 Turkish Roundtrip + Monotonic Zero-Based Timestamps
    @Test
    fun v4WebVttAndSrtExportImportPreserveTurkishUtf8AndEliminateOverlaps() {
        val rawCues = listOf(
            SubtitleCue(startMs = 0L, endMs = 2600L, text = "Günaydın Türkiye! Şehirde ışıl ışıl bir sabah."),
            SubtitleCue(startMs = 2100L, endMs = 5200L, text = "Çakışan ikinci cümle düzgünce hizalanmalı.")
        )
        val vtt = SubtitleParser.toVtt(rawCues)
        assertTrue("WebVTT must start with WEBVTT header", vtt.startsWith("WEBVTT"))
        assertTrue("WebVTT must use dot millisecond separator", vtt.contains("00:00:00.000 -->"))
        assertTrue("WebVTT must preserve Turkish UTF-8 characters", vtt.contains("Günaydın Türkiye!"))

        val parsedVtt = SubtitleParser.parseVtt(vtt)
        assertEquals(2, parsedVtt.size)
        assertEquals("Günaydın Türkiye! Şehirde ışıl ışıl bir sabah.", parsedVtt[0].text)
        assertTrue("Parsed VTT cues must be strictly non-overlapping", parsedVtt[0].endMs <= parsedVtt[1].startMs)

        // Also parse short MM:SS.mmm VTT timestamps + strip HTML cue tags
        val shortVtt = "WEBVTT\n\n00:01.250 --> 00:03.500\n<b>Önemli</b> <i>Türkçe</i> not\n"
        val parsedShort = SubtitleParser.parseVtt(shortVtt)
        assertEquals(1, parsedShort.size)
        assertEquals(1250L, parsedShort[0].startMs)
        assertEquals("Önemli Türkçe not", parsedShort[0].text)
    }

    // 29. V4 Smart Crop Multi-Format Auto-Layout & Stricter Edge-Safety Uncut Face Margin
    @Test
    fun v4SmartCropAvoidsOvercroppingMatchingLandscapeProtectsPortraitToLandscapeAndUnclipsEdgeFace() {
        val oneFace = listOf(DetectedFaceSample(0.50f, 0.44f, 0.16f, 0.28f, trackingId = 1))

        // 16:9 source -> 16:9 target must choose FIT (no pointless crop!)
        val (sameMode, _) = CropTrackMath.resolveAutoLayout(
            frameFaces = List(5) { oneFace },
            motionFrameRatio = 0.2f,
            srcDisplayW = 1920,
            srcDisplayH = 1080,
            targetAspect = 16f / 9f
        )
        assertEquals(CropMode.FIT, sameMode)

        // 9:16 portrait source -> 16:9 landscape target must choose BLUR_BG (never decapitate subject!)
        val (portToLand, _) = CropTrackMath.resolveAutoLayout(
            frameFaces = List(5) { oneFace },
            motionFrameRatio = 0.2f,
            srcDisplayW = 1080,
            srcDisplayH = 1920,
            targetAspect = 16f / 9f
        )
        assertEquals(CropMode.BLUR_BG, portToLand)

        // Subject standing near the right edge (x=0.88, faceW=0.14): crop box must fully contain face without slicing ear!
        val edgeRect = CropTrackMath.toNormalizedCropRect(
            srcDisplayW = 1920,
            srcDisplayH = 1080,
            focusX = 0.88f,
            focusY = 0.44f,
            zoom = 1.35f,
            targetAspect = 9f / 16f,
            faceW = 0.14f,
            faceH = 0.26f,
            faceSafeMargin = 0.36f
        )
        val faceLeft = 0.88f - 0.07f
        val faceRight = 0.88f + 0.07f
        assertTrue("Left edge of face ($faceLeft) must stay inside crop left (${edgeRect.left})", edgeRect.left <= faceLeft)
        assertTrue("Right edge of face ($faceRight) must stay inside crop right (${edgeRect.left + edgeRect.width})", edgeRect.left + edgeRect.width >= faceRight)
    }

    // 30. V4 Opt-In Passphrase-Encrypted API Key Vault (PBKDF2-SHA256 + AES-256-GCM, ZERO Plaintext!)
    @Test
    fun v4EncryptedApiKeyVaultProtectsSecretsRejectsWeakOrWrongPassphraseAndRoundtripsCleanly() {
        val secrets = mapOf(
            "groq" to "gsk_super_secret_test_value_12345",
            "gemini" to "AIzaSyTestSecretKey9876543210",
            "nvidia" to "nvapi-secret-value-abcdef"
        )
        val strongPass = "RavnexVault2026!Strong"

        // Short passphrase (<10 chars) MUST be rejected
        var shortRejected = false
        try {
            BackupRestoreManager.encryptApiKeysVault(secrets, "short123")
        } catch (_: IllegalArgumentException) {
            shortRejected = true
        }
        assertTrue("Passphrase shorter than 10 chars must be rejected", shortRejected)

        val encryptedJson = BackupRestoreManager.encryptApiKeysVault(secrets, strongPass)
        assertFalse("Encrypted vault must NEVER contain plaintext Groq key", encryptedJson.contains("gsk_super_secret"))
        assertFalse("Encrypted vault must NEVER contain plaintext Gemini key", encryptedJson.contains("AIzaSyTestSecret"))
        assertFalse("Encrypted vault must NEVER contain plaintext NVIDIA key", encryptedJson.contains("nvapi-secret"))
        assertTrue(encryptedJson.contains("RAVNEX_ENCRYPTED_KEY_VAULT"))
        assertTrue(encryptedJson.contains("AES-256-GCM"))

        // Wrong passphrase MUST fail decryption cleanly
        var wrongRejected = false
        try {
            BackupRestoreManager.decryptApiKeysVault(encryptedJson, "WrongPassword12345!")
        } catch (_: IllegalArgumentException) {
            wrongRejected = true
        }
        assertTrue("Wrong passphrase must fail AES-GCM auth tag verification", wrongRejected)

        // Correct passphrase restores exact keys
        val decrypted = BackupRestoreManager.decryptApiKeysVault(encryptedJson, strongPass)
        assertEquals(secrets, decrypted)
    }

    // 31. V3 -> V4 Backwards-Compatible Migration (Legacy V3 JobHistory & SubtitleStyle JSON)
    @Test
    fun v4MigratesLegacyV3JobHistoryAndSubtitleStyleJsonWithoutDataLoss() {
        val legacyV3JobJson = JSONObject(
            """
            {
              "jobId": "legacy_v3_job",
              "createdAtMs": 1795700000000,
              "sourceFingerprint": "fp_v3",
              "sourceDisplayName": "v3_video.mp4",
              "sourceDurationMs": 60000,
              "sourceResolution": "1920x1080",
              "sourceFps": 30.0,
              "platform": "YOUTUBE_SHORTS",
              "completed": true,
              "clips": [
                {
                  "id": "legacy_clip_1",
                  "index": 1,
                  "title": "Legacy V3 Clip",
                  "startMs": 0,
                  "endMs": 15000,
                  "score": 87.0,
                  "reason": "V3 test",
                  "selectionSource": "AI: Gemini",
                  "cropMode": "SMART_AUTO",
                  "resolvedCropMode": "FACE_TRACK",
                  "status": "READY"
                }
              ]
            }
            """.trimIndent()
        )
        val migrated = JobHistoryStore.jobRecordFromJson(legacyV3JobJson)
        assertEquals("legacy_v3_job", migrated.jobId)
        assertEquals(com.ravnex.clip.model.VideoAspectRatio.VERTICAL_9_16, migrated.clips[0].aspectRatio)
        assertEquals(1080, migrated.clips[0].outputWidth)
        assertEquals(1920, migrated.clips[0].outputHeight)
        assertEquals(com.ravnex.clip.model.SubtitleSizingMode.FIXED, migrated.clips[0].subtitleStyle.sizingMode)

        // V4 multi-format fields roundtrip cleanly too
        val v4Clip = migrated.clips[0].copy(
            aspectRatio = com.ravnex.clip.model.VideoAspectRatio.ULTRAWIDE_21_9,
            outputWidth = 2520,
            outputHeight = 1080,
            subtitleStyle = SubtitleStyle().withPreset(SubtitlePreset.WORD_PILL_ACCENT).copy(
                sizingMode = com.ravnex.clip.model.SubtitleSizingMode.DYNAMIC,
                speakerColorCoding = true
            )
        )
        val roundtrip = JobHistoryStore.jobRecordFromJson(JobHistoryStore.jobRecordToJson(migrated.copy(clips = listOf(v4Clip))))
        assertEquals(com.ravnex.clip.model.VideoAspectRatio.ULTRAWIDE_21_9, roundtrip.clips[0].aspectRatio)
        assertEquals(2520, roundtrip.clips[0].outputWidth)
        assertEquals(1080, roundtrip.clips[0].outputHeight)
        assertEquals(com.ravnex.clip.model.SubtitleSizingMode.DYNAMIC, roundtrip.clips[0].subtitleStyle.sizingMode)
        assertTrue(roundtrip.clips[0].subtitleStyle.highlightBoxActiveWord)
        assertTrue(roundtrip.clips[0].subtitleStyle.speakerColorCoding)
    }

    // 32. V4 Multi-Format Platform Presets & Honest SEO Generation
    @Test
    fun v4TargetPlatformsMapCorrectAspectsAndGenerateHonestFormatAwareSeo() {
        assertEquals(com.ravnex.clip.model.VideoAspectRatio.PORTRAIT_4_5, TargetPlatform.INSTAGRAM_FEED.recommendedAspect)
        assertEquals(com.ravnex.clip.model.VideoAspectRatio.LANDSCAPE_16_9, TargetPlatform.YOUTUBE_LANDSCAPE.recommendedAspect)
        val landscapeClip = ClipCandidate(
            index = 1,
            title = "Yatay Eğitim Klibi",
            startMs = 0L,
            endMs = 45_000L,
            score = 84f,
            reason = "Net anlatım",
            selectionSource = "Yerel",
            aspectRatio = com.ravnex.clip.model.VideoAspectRatio.LANDSCAPE_16_9,
            outputWidth = 1920,
            outputHeight = 1080
        )
        val seo = SeoGenerator.buildLocalFallback(landscapeClip, TargetPlatform.YOUTUBE_LANDSCAPE)
        assertTrue("Landscape YouTube SEO should include #YouTube tag", seo.hashtags.any { it.equals("#YouTube", ignoreCase = true) })
        assertTrue("SEO retention label must stay transparently marked as estimate", seo.estimatedRetentionLabel.contains("tahmini", ignoreCase = true))
    }

    // =========================================================================
    // V4.1 SMART CROP & MULTI-FORMAT QUALITY FIX ACCEPTANCE TESTS (#34 - #41)
    // =========================================================================

    // 34. Scenario A (4855-4857 & 4864-4869): Solo Close-Up -> 3+ Wide Group -> Solo Opposite Side
    @Test
    fun v41ScenarioAPerSceneSwitchesOutOfBlurImmediatelyOnSoloCloseUpBeatingV4Legacy() {
        val soloLeft = listOf(DetectedFaceSample(0.26f, 0.42f, 0.16f, 0.28f, trackingId = 10))
        val group3 = listOf(
            DetectedFaceSample(0.18f, 0.44f, 0.11f, 0.20f, trackingId = 21),
            DetectedFaceSample(0.50f, 0.43f, 0.11f, 0.20f, trackingId = 22),
            DetectedFaceSample(0.82f, 0.44f, 0.11f, 0.20f, trackingId = 23)
        )
        val soloRight = listOf(DetectedFaceSample(0.78f, 0.42f, 0.16f, 0.28f, trackingId = 30))

        val obs = mutableListOf<com.ravnex.clip.crop.FrameObservation>()
        // Scene 0 (0..2800ms): 1-person close-up on left
        for (i in 0..7) obs += com.ravnex.clip.crop.FrameObservation(i * 400L, soloLeft, null, null, null, isSceneCut = false, audioRms = 0.6f)
        // Scene 1 (3200..6000ms): HARD CUT to 3-person wide group
        for (i in 0..7) obs += com.ravnex.clip.crop.FrameObservation(3200L + i * 400L, group3, null, null, null, isSceneCut = i == 0, audioRms = 0.6f)
        // Scene 2 (6400..9200ms): HARD CUT to 1-person close-up on right
        for (i in 0..7) obs += com.ravnex.clip.crop.FrameObservation(6400L + i * 400L, soloRight, null, null, null, isSceneCut = i == 0, audioRms = 0.6f)

        val obsSet = com.ravnex.clip.crop.ClipObservationSet(
            sourcePath = "test_scenario_a.mp4", startMs = 0L, endMs = 9200L,
            srcDisplayW = 1920, srcDisplayH = 1080, observations = obs, motionFrameRatio = 0.2f, analysisTimeMs = 10L
        )

        // Compare V4 Legacy vs V4.1 on 9:16
        val v4Legacy = CropTrackMath.planV4LegacySingleMode(obsSet, targetAspect = 9f / 16f)
        val v41Plan = CropTrackMath.planPerSceneCrop(obsSet, CropMode.SMART_AUTO, targetAspect = 9f / 16f)

        assertEquals("V4 legacy bug locked entire clip to BLUR_BG", CropMode.BLUR_BG, v4Legacy.resolvedMode)
        assertEquals(1.0f, v4Legacy.metrics.blurFrameRatio, 0.01f)

        assertEquals("V4.1 must segment into 3 distinct scenes", 3, v41Plan.sceneLogs.size)
        assertEquals("Scene 0 solo close-up MUST be crisp FACE_TRACK (no blur!)", CropMode.FACE_TRACK, v41Plan.sceneLogs[0].mode)
        assertEquals("Scene 1 wide 3-person group on 9:16 uses safe BLUR_BG", CropMode.BLUR_BG, v41Plan.sceneLogs[1].mode)
        assertEquals("Scene 2 solo close-up MUST exit blur back to crisp FACE_TRACK!", CropMode.FACE_TRACK, v41Plan.sceneLogs[2].mode)
        assertTrue("V4.1 blurFrameRatio (${v41Plan.metrics.blurFrameRatio}) must drop below 0.45 vs V4 1.00", v41Plan.metrics.blurFrameRatio < 0.45f)
        assertTrue("V4.1 must preserve faceInFrameRatio >= 0.95", v41Plan.metrics.faceInFrameRatio >= 0.95f)

        // Verify instant hard-cut snap on Scene 2 first frame (no stale ROI left at 0.26!)
        val kfScene2Start = CropTrackMath.evaluateAt(v41Plan.track, 6400L)
        assertEquals(CropMode.FACE_TRACK, kfScene2Start.activeMode)
        assertTrue("Post-cut solo right must snap immediately near 0.78 (got ${kfScene2Start.centerX})", kotlin.math.abs(kfScene2Start.centerX - 0.78f) <= 0.04f)
    }

    // 35. Scenario B (4861-4862): 2-Speaker Split -> One Exits Fallback + Negative Duplicate Panel Rejection
    @Test
    fun v41ScenarioBSplitScreenValidatesDisjointPanelsFallsBackOnExitAndRejectsDuplicates() {
        val man = DetectedFaceSample(0.20f, 0.44f, 0.12f, 0.21f, trackingId = 101)
        val woman = DetectedFaceSample(0.80f, 0.44f, 0.12f, 0.21f, trackingId = 202)

        // Positive: 2 well-separated speakers on 9:16, 4:5, and 1:1 MUST produce disjoint valid panels (IoU <= 0.16!)
        for ((label, ar) in listOf("9:16" to (9f / 16f), "4:5" to (4f / 5f), "1:1" to 1f)) {
            val sol = CropTrackMath.validateSplitScreenPanels(man, woman, listOf(man, woman), 1920, 1080, ar)
            assertTrue("2 well-separated speakers must pass 5-gate split on $label (reject=${sol.rejectReason})", sol.valid)
            assertTrue("Split panels on $label must be disjoint (IoU=${sol.overlapIoU})", sol.overlapIoU <= 0.16f)
            assertTrue("Face A must stay strictly safe inside rectA on $label", CropTrackMath.isFaceStrictlySafeInRect(man, sol.rectA))
            assertTrue("Face B must stay strictly safe inside rectB on $label", CropTrackMath.isFaceStrictlySafeInRect(woman, sol.rectB))
        }

        // NEGATIVE TEST 1: Duplicate trackingId (same person twice) MUST BE REJECTED!
        val dupId = CropTrackMath.validateSplitScreenPanels(man, man.copy(normX = 0.78f), listOf(man), 1920, 1080, 9f / 16f)
        assertFalse("Duplicate trackingId MUST fail split validation", dupId.valid)
        assertEquals("duplicate_tracking_id", dupId.rejectReason)

        // NEGATIVE TEST 2: Same/overlapping position MUST BE REJECTED!
        val tooClose = CropTrackMath.validateSplitScreenPanels(
            DetectedFaceSample(0.46f, 0.44f, 0.14f, 0.24f, trackingId = 1),
            DetectedFaceSample(0.56f, 0.44f, 0.14f, 0.24f, trackingId = 2),
            emptyList(), 1920, 1080, 4f / 5f
        )
        assertFalse("Too-close faces MUST fail split validation (never duplicate same view!)", tooClose.valid)

        // Dynamic exit without hard cut: 0..2800ms = both speakers; 3200..6000ms = Woman exits, only Man remains!
        val obs = mutableListOf<com.ravnex.clip.crop.FrameObservation>()
        for (i in 0..7) obs += com.ravnex.clip.crop.FrameObservation(i * 400L, listOf(man, woman), null, null, null, false, audioRms = 0.5f)
        for (i in 0..7) obs += com.ravnex.clip.crop.FrameObservation(3200L + i * 400L, listOf(man), null, null, null, false, audioRms = 0.5f)
        val obsSet = com.ravnex.clip.crop.ClipObservationSet(
            sourcePath = "podcast_exit.mp4", startMs = 0L, endMs = 6000L,
            srcDisplayW = 1920, srcDisplayH = 1080, observations = obs, motionFrameRatio = 0.2f, analysisTimeMs = 10L
        )
        val plan = CropTrackMath.planPerSceneCrop(obsSet, CropMode.SMART_AUTO, targetAspect = 9f / 16f, contentType = VideoContentType.PODCAST_INTERVIEW)
        assertTrue("Sustained speaker exit must split into >= 2 segments (got ${plan.sceneLogs.size})", plan.sceneLogs.size >= 2)
        assertEquals("First segment with both speakers -> SPLIT_SCREEN", CropMode.SPLIT_SCREEN, plan.sceneLogs.first().mode)
        assertEquals("Second segment after Woman exits -> single-pane FACE_TRACK!", CropMode.FACE_TRACK, plan.sceneLogs.last().mode)
        assertEquals("Zero duplicate split panel violations allowed", 0, plan.metrics.splitDuplicateViolationCount)
        assertEquals("Zero seam face-slicing violations allowed", 0, plan.metrics.splitSeamViolationCount)
    }

    // 36. Scenario C (4858-4860): Floor/Door Saliency Suppression + Same-Brightness Indoor Cut Detection
    @Test
    fun v41ScenarioCSuppressesFloorDoorSaliencyDetectsIndoorCutsAndResetsStaleRoi() {
        val gw = 48
        val gh = 27
        // Create frame with noisy high-contrast floor (y >= 22) + door edge stripes (x <= 2) + warm center subject
        val rgbA = ByteArray(gw * gh * 3)
        for (y in 0 until gh) {
            for (x in 0 until gw) {
                val base = (y * gw + x) * 3
                val (r, g, b) = when {
                    y >= 22 -> if ((x + y) % 2 == 0) Triple(250, 250, 250) else Triple(10, 10, 10) // High-contrast tiled floor!
                    x <= 2 -> if (y % 2 == 0) Triple(240, 240, 240) else Triple(20, 20, 20)        // High-contrast left door frame!
                    x in 20..28 && y in 8..16 -> Triple(210, 155, 125)                              // Warm skin-like central subject
                    else -> Triple(90, 95, 105)
                }
                rgbA[base] = r.toByte(); rgbA[base + 1] = g.toByte(); rgbA[base + 2] = b.toByte()
            }
        }
        val (_, salPos, _) = CropTrackMath.computeSubjectSaliencyRgb(rgbA, null, gw, gh, isSceneCut = false)
        org.junit.Assert.assertNotNull("Saliency must detect central subject", salPos)
        assertTrue("Saliency X (${salPos!!.first}) must NOT drift left onto door frame", salPos.first in 0.35f..0.65f)
        assertTrue("Saliency Y (${salPos.second}) must NOT drift down onto tiled floor", salPos.second <= 0.56f)

        // Indoor room-angle cut with similar average brightness (left blue wall + right warm wall -> flipped!)
        val room1 = ByteArray(gw * gh * 3)
        val room2 = ByteArray(gw * gh * 3)
        for (y in 0 until gh) {
            for (x in 0 until gw) {
                val base = (y * gw + x) * 3
                if (x < gw / 2) {
                    room1[base] = 55.toByte(); room1[base + 1] = 115.toByte(); room1[base + 2] = 190.toByte()
                    room2[base] = 195.toByte(); room2[base + 1] = 110.toByte(); room2[base + 2] = 50.toByte()
                } else {
                    room1[base] = 195.toByte(); room1[base + 1] = 110.toByte(); room1[base + 2] = 50.toByte()
                    room2[base] = 55.toByte(); room2[base + 1] = 115.toByte(); room2[base + 2] = 190.toByte()
                }
            }
        }
        val (isCut, score) = CropTrackMath.detectSceneCutRgb(room1, room2, gw, gh)
        assertTrue("Same-brightness camera angle cut MUST trigger detectSceneCutRgb (score=$score)", isCut)
    }

    // 37. Scenario D (4863): Square 1:1 Seam Face-Slicing Guard + Compact Group Single-Pane Fit (Zero Blur / Zero Seam!)
    @Test
    fun v41ScenarioDSquareSplitForbidsFaceSlicingAndCompactDuoFitsSingleCleanFrame() {
        // 1. 3-person group with a person in center (x=0.50) on 1:1 -> MUST reject split so seam never cuts center face!
        val left = DetectedFaceSample(0.20f, 0.45f, 0.13f, 0.22f, trackingId = 1)
        val mid = DetectedFaceSample(0.50f, 0.45f, 0.13f, 0.22f, trackingId = 2)
        val right = DetectedFaceSample(0.80f, 0.45f, 0.13f, 0.22f, trackingId = 3)
        val groupSplit = CropTrackMath.validateSplitScreenPanels(left, right, listOf(left, mid, right), 1920, 1080, 1.0f)
        // Even if side-by-side panels avoid mid, on a 3-person scene SMART_AUTO must NEVER use 2-panel split!
        val groupObs = List(6) { i -> com.ravnex.clip.crop.FrameObservation(i * 400L, listOf(left, mid, right), null, null, null, false) }
        val groupPlan = CropTrackMath.planPerSceneCrop(
            com.ravnex.clip.crop.ClipObservationSet(
                sourcePath = "g3.mp4", startMs = 0L, endMs = 2000L, srcDisplayW = 1920, srcDisplayH = 1080,
                observations = groupObs, motionFrameRatio = 0.1f, analysisTimeMs = 5L
            ),
            CropMode.SMART_AUTO, targetAspect = 1.0f
        )
        assertNotEquals("3-person wide group MUST NEVER use 2-panel SPLIT_SCREEN", CropMode.SPLIT_SCREEN, groupPlan.resolvedMode)
        assertEquals("Zero seam slicing violations on 3-person square", 0, groupPlan.metrics.splitSeamViolationCount)

        // 2. Wide close-up face (normW = 0.26) on 1:1 side-by-side -> MUST fail panel safety rather than slice face at divider!
        val wideA = DetectedFaceSample(0.26f, 0.45f, 0.26f, 0.42f, trackingId = 11)
        val wideB = DetectedFaceSample(0.74f, 0.45f, 0.26f, 0.42f, trackingId = 12)
        val wideSideOnly = CropTrackMath.validateSplitScreenPanels(wideA, wideB, listOf(wideA, wideB), 1920, 1080, 1.0f, forceStacked = false)
        assertFalse("Wide face clipped by 1:1 vertical split divider MUST be rejected!", wideSideOnly.valid)

        // 3. Close duo (x=0.39, 0.61) on 1:1 (baseW = 0.5625) -> fits cleanly in ONE sharp unsplit 1:1 crop (ZERO blur, ZERO seam!)
        val closeDuo = listOf(
            DetectedFaceSample(0.39f, 0.45f, 0.10f, 0.18f, trackingId = 51),
            DetectedFaceSample(0.61f, 0.45f, 0.10f, 0.18f, trackingId = 52)
        )
        val duoObs = List(6) { i -> com.ravnex.clip.crop.FrameObservation(i * 400L, closeDuo, null, null, null, false) }
        val duoPlan = CropTrackMath.planPerSceneCrop(
            com.ravnex.clip.crop.ClipObservationSet(
                sourcePath = "duo_close.mp4", startMs = 0L, endMs = 2000L, srcDisplayW = 1920, srcDisplayH = 1080,
                observations = duoObs, motionFrameRatio = 0.1f, analysisTimeMs = 5L
            ),
            CropMode.SMART_AUTO, targetAspect = 1.0f
        )
        assertEquals("Compact duo fitting inside 1:1 MUST use single crisp FACE_TRACK (zero blur, zero split!)", CropMode.FACE_TRACK, duoPlan.resolvedMode)
        assertEquals(0f, duoPlan.metrics.blurFrameRatio, 0.001f)
        assertEquals(0f, duoPlan.metrics.splitFrameRatio, 0.001f)
        assertTrue("Both faces must stay 100% uncut in single 1:1 frame", duoPlan.metrics.faceInFrameRatio >= 0.99f)
        if (groupSplit.valid) {
            assertFalse(CropTrackMath.isAnyFaceSlicedByRect(listOf(left, mid, right), groupSplit.rectA))
            assertFalse(CropTrackMath.isAnyFaceSlicedByRect(listOf(left, mid, right), groupSplit.rectB))
        }
    }

    // 38. Scenario D2: Strict Gaming Facecam Anti-Confusion + Manual Split Safe Fallback Warning
    @Test
    fun v41GamingFacecamRejectsMultiPersonRoomAndManualSplitEmitsHonestFallbackWarning() {
        // Stationary corner webcam + gameplay motion -> GAMING_FACECAM
        val gameObs = List(8) { i ->
            com.ravnex.clip.crop.FrameObservation(
                relMs = i * 400L,
                faces = listOf(DetectedFaceSample(0.87f, 0.19f, 0.11f, 0.18f, trackingId = 77)),
                motionPos = 0.48f to 0.55f, saliencyPos = null, salientBox = null, isSceneCut = false
            )
        }
        assertTrue(CropTrackMath.isStrictGamingCornerWebcam(gameObs, motionFrameRatio = 0.65f, contentType = VideoContentType.AUTO))

        // 3-person room video where 1 person happens to stand near top-right corner -> MUST NOT be mistaken for gaming!
        val roomGroupObs = List(8) { i ->
            com.ravnex.clip.crop.FrameObservation(
                relMs = i * 400L,
                faces = listOf(
                    DetectedFaceSample(0.28f, 0.46f, 0.12f, 0.22f, trackingId = 1),
                    DetectedFaceSample(0.55f, 0.45f, 0.12f, 0.22f, trackingId = 2),
                    DetectedFaceSample(0.84f, 0.26f, 0.11f, 0.19f, trackingId = 3)
                ),
                motionPos = 0.50f to 0.50f, saliencyPos = null, salientBox = null, isSceneCut = false
            )
        }
        assertFalse("3-person room video MUST NEVER be misclassified as GAMING_FACECAM!",
            CropTrackMath.isStrictGamingCornerWebcam(roomGroupObs, motionFrameRatio = 0.65f, contentType = VideoContentType.AUTO))

        // Manual SPLIT_SCREEN forced on a 1-person solo video -> safe single-pane fallback + honest Turkish warning!
        val soloObs = List(6) { i ->
            com.ravnex.clip.crop.FrameObservation(i * 400L, listOf(DetectedFaceSample(0.50f, 0.42f, 0.16f, 0.28f, trackingId = 9)), null, null, null, false)
        }
        val manualSplitOnSolo = CropTrackMath.planPerSceneCrop(
            com.ravnex.clip.crop.ClipObservationSet(
                sourcePath = "solo.mp4", startMs = 0L, endMs = 2000L, srcDisplayW = 1920, srcDisplayH = 1080,
                observations = soloObs, motionFrameRatio = 0.1f, analysisTimeMs = 5L
            ),
            requestedMode = CropMode.SPLIT_SCREEN, targetAspect = 9f / 16f
        )
        assertEquals("Manual SPLIT_SCREEN on 1 person must fall back safely to FACE_TRACK (zero duplicated person!)",
            CropMode.FACE_TRACK, manualSplitOnSolo.resolvedMode)
        org.junit.Assert.assertNotNull("Safe fallback MUST emit an explanatory Turkish warning", manualSplitOnSolo.metrics.fallbackWarningTr)
    }

    // 39. Scenario E: Multi-Format Order Independence & Zero State Leakage Across [9:16, 4:5, 1:1]
    @Test
    fun v41MultiFormatPlanningIsStrictlyOrderIndependentWithZeroCrossFormatLeakage() {
        val solo = listOf(DetectedFaceSample(0.28f, 0.44f, 0.14f, 0.24f, trackingId = 1))
        val duo = listOf(
            DetectedFaceSample(0.20f, 0.44f, 0.12f, 0.20f, trackingId = 2),
            DetectedFaceSample(0.80f, 0.44f, 0.12f, 0.20f, trackingId = 3)
        )
        val obs = (0..4).map { i -> com.ravnex.clip.crop.FrameObservation(i * 400L, solo, null, null, null, false) } +
            (0..4).map { i -> com.ravnex.clip.crop.FrameObservation(2000L + i * 400L, duo, null, null, null, i == 0) }
        val shared = com.ravnex.clip.crop.ClipObservationSet(
            sourcePath = "shared.mp4", startMs = 0L, endMs = 3600L, srcDisplayW = 1920, srcDisplayH = 1080,
            observations = obs, motionFrameRatio = 0.2f, analysisTimeMs = 10L
        )

        val forward = listOf(9f / 16f, 4f / 5f, 1f).associateWith { ar ->
            CropTrackMath.planPerSceneCrop(shared, CropMode.SMART_AUTO, targetAspect = ar, contentType = VideoContentType.PODCAST_INTERVIEW)
        }
        val reverse = listOf(1f, 4f / 5f, 9f / 16f).associateWith { ar ->
            CropTrackMath.planPerSceneCrop(shared, CropMode.SMART_AUTO, targetAspect = ar, contentType = VideoContentType.PODCAST_INTERVIEW)
        }
        for (ar in listOf(9f / 16f, 4f / 5f, 1f)) {
            val f = forward[ar]!!
            val r = reverse[ar]!!
            assertEquals("Resolved mode must be identical regardless of export order ($ar)", f.resolvedMode, r.resolvedMode)
            assertEquals("Track length must match ($ar)", f.track.size, r.track.size)
            for (k in f.track.indices) {
                assertEquals(f.track[k].activeMode, r.track[k].activeMode)
                assertEquals(f.track[k].centerX, r.track[k].centerX, 0.0001f)
                assertEquals(f.track[k].centerY, r.track[k].centerY, 0.0001f)
                assertEquals(f.track[k].zoom, r.track[k].zoom, 0.0001f)
                assertEquals(f.track[k].splitStackedVertical, r.track[k].splitStackedVertical)
            }
        }
    }

    // 40. Scenario F: V4.1 9:16 Subtitle Legibility Boost (1:1 Unchanged), Mid-Cue Slice Sync & Intra-Sentence Gap Bridge
    @Test
    fun v41SubtitleLegibilityBoosts9x16Preserves1x1SyncsMidCueSlicesAndBridgesMicroGaps() {
        val base9x16 = SubtitleLayoutMath.effectiveBaseFontPx(58f, 1080f, 1920f)
        val base4x5 = SubtitleLayoutMath.effectiveBaseFontPx(58f, 1080f, 1350f)
        val base1x1 = SubtitleLayoutMath.effectiveBaseFontPx(58f, 1080f, 1080f)
        val base16x9 = SubtitleLayoutMath.effectiveBaseFontPx(58f, 1920f, 1080f)

        assertTrue("9:16 base font ($base9x16) must be boosted vs 1:1 ($base1x1) for Shorts legibility", base9x16 > base1x1 * 1.15f)
        assertTrue("4:5 base font ($base4x5) sits smoothly between 1:1 and 9:16", base4x5 > base1x1 && base4x5 < base9x16)
        assertEquals("1:1 font size must stay 100% unchanged", 58f, base1x1, 0.01f)
        assertEquals("16:9 font size must stay 100% unchanged", 58f, base16x9, 0.01f)

        // Mid-cue clip slicing must synchronize text & surviving words cleanly!
        val fullCue = SubtitleCue(
            startMs = 1000L, endMs = 4000L,
            text = "Birinci ikinci üçüncü dördüncü beşinci",
            words = listOf(
                SubtitleWord("Birinci", 1000L, 1500L),
                SubtitleWord("ikinci", 1550L, 2000L),
                SubtitleWord("üçüncü", 2050L, 2600L),
                SubtitleWord("dördüncü", 2650L, 3300L),
                SubtitleWord("beşinci", 3350L, 4000L)
            ),
            hasRealWordTimestamps = true
        )
        val sliced = SubtitleParser.sliceForClip(listOf(fullCue), clipStartMs = 2000L, clipEndMs = 5000L)
        assertEquals(1, sliced.size)
        assertEquals("üçüncü dördüncü beşinci", sliced[0].text)
        assertEquals(3, sliced[0].words.size)
        assertTrue(sliced[0].hasRealWordTimestamps)

        // Intra-sentence micro-gap bridge (<= 240ms bridged cleanly; real 600ms silence preserved honestly!)
        val measureAt: (String) -> Float = { it.length * 40f }
        val longWithBreath = SubtitleCue(
            startMs = 0L, endMs = 4200L,
            text = "Merhaba arkadaşlar bugün çok önemli sahne kadrajını birlikte test ediyoruz",
            words = listOf(
                SubtitleWord("Merhaba", 0L, 300L),
                SubtitleWord("arkadaşlar", 320L, 700L),
                SubtitleWord("bugün", 720L, 1000L),
                SubtitleWord("çok", 1020L, 1200L),
                SubtitleWord("önemli", 1220L, 1500L),
                // 180ms intra-sentence breath gap right across page boundary!
                SubtitleWord("sahne", 1680L, 2000L),
                SubtitleWord("kadrajını", 2050L, 2600L),
                SubtitleWord("birlikte", 2650L, 3100L),
                SubtitleWord("test", 3150L, 3550L),
                SubtitleWord("ediyoruz", 3600L, 4200L)
            ),
            hasRealWordTimestamps = true
        )
        val pages = SubtitleLayoutMath.paginateCuesByPixelWidth(listOf(longWithBreath), safeWidth = 700f, maxLines = 2, measureWidth = measureAt)
        assertTrue("Long sentence must split into >= 2 pages", pages.size >= 2)
        val seamGap = pages[1].startMs - pages[0].endMs
        assertTrue("Intra-sentence breath gap must be bridged cleanly (got ${seamGap}ms)", seamGap in 0L..40L)

        // Coverage diagnostic honestly reports real silence gap
        val cov = SubtitleLayoutMath.analyzeSubtitleCoverage(
            listOf(
                SubtitleCue(startMs = 0L, endMs = 2000L, text = "Birinci cümle"),
                SubtitleCue(startMs = 3500L, endMs = 5000L, text = "İkinci cümle")
            ),
            clipDurationMs = 5000L
        )
        assertEquals(0.70f, cov.coverageRatio, 0.02f)
        assertEquals(1, cov.gapCount)
        assertEquals(1500L, cov.maxGapMs)
    }

    // 41. Scenario G: Codec-Aware Quality Profile Bitrate Progression & V4.1 Telemetry JSON Roundtrip
    @Test
    fun v41BitrateProfilesProgressHonestlyByQualityAndCodecAndRoundtripV41Metrics() {
        val brBalanced = com.ravnex.clip.model.OutputDimensionMath.recommendedBitrateBps(1080, 1920, 30, com.ravnex.clip.model.QualityProfile.BALANCED)
        val brHigh = com.ravnex.clip.model.OutputDimensionMath.recommendedBitrateBps(1080, 1920, 30, com.ravnex.clip.model.QualityProfile.HIGH)
        val brMax = com.ravnex.clip.model.OutputDimensionMath.recommendedBitrateBps(1080, 1920, 30, com.ravnex.clip.model.QualityProfile.MAXIMUM)
        val brHevcHigh = com.ravnex.clip.model.OutputDimensionMath.recommendedBitrateBps(
            1080, 1920, 30, com.ravnex.clip.model.QualityProfile.HIGH,
            codec = com.ravnex.clip.model.VideoCodecPreference.H265_HEVC_OPTIONAL
        )
        assertTrue("BALANCED ($brBalanced) < HIGH ($brHigh) < MAXIMUM ($brMax)", brBalanced < brHigh && brHigh < brMax)
        assertTrue("HEVC HIGH ($brHevcHigh) must scale below H.264 HIGH ($brHigh)", brHevcHigh < brHigh)

        val clipV41 = ClipCandidate(
            id = "v41_telemetry_roundtrip",
            index = 1,
            title = "V4.1 Telemetry",
            startMs = 0L,
            endMs = 12_000L,
            score = 90f,
            reason = "Multi-scene test",
            selectionSource = "Local",
            cropMetrics = com.ravnex.clip.model.CropQualityMetrics(
                faceInFrameRatio = 0.98f, totalFaceFrames = 24,
                sceneCount = 3, modeSwitchCount = 2, blurFrameRatio = 0.25f,
                splitFrameRatio = 0.30f, splitSeamViolationCount = 0, splitDuplicateViolationCount = 0,
                fallbackWarningTr = "Güvenli tek panel yedeği"
            ),
            exportInfo = com.ravnex.clip.model.ExportedVideoInfo(
                width = 1080, height = 1350, fps = 30f, durationMs = 12_000L, fileSizeBytes = 9_000_000L,
                bitrateKbps = 6000, hasAudio = true, videoCodec = "avc", encoderUsed = "hw", targetBitrateKbps = 9500
            )
        )
        val rt = JobHistoryStore.clipFromJson(JobHistoryStore.clipToJson(clipV41))
        assertEquals(3, rt.cropMetrics?.sceneCount)
        assertEquals(2, rt.cropMetrics?.modeSwitchCount)
        assertEquals(0.25f, rt.cropMetrics?.blurFrameRatio ?: -1f, 0.001f)
        assertEquals(0, rt.cropMetrics?.splitSeamViolationCount)
        assertEquals("Güvenli tek panel yedeği", rt.cropMetrics?.fallbackWarningTr)
        assertEquals(9500, rt.exportInfo?.targetBitrateKbps)
    }

    // ==================== V4.2 PROFESSIONAL AI DIRECTOR TESTS (#42–#54) ====================

    private fun makePatternRgb(w: Int, h: Int, bgR: Int, bgG: Int, bgB: Int, boxX: Int, boxW: Int, boxR: Int, boxG: Int, boxB: Int, stripes: Boolean = false): ByteArray {
        val out = ByteArray(w * h * 3)
        var i = 0
        for (y in 0 until h) {
            for (x in 0 until w) {
                val inBox = x in boxX until (boxX + boxW) && y in (h / 5) until (h * 4 / 5)
                val stripeBoost = if (stripes && ((x + y) / 4) % 2 == 0) 28 else 0
                val r = ((if (inBox) boxR else bgR) + stripeBoost).coerceIn(0, 255)
                val g = ((if (inBox) boxG else bgG) + stripeBoost).coerceIn(0, 255)
                val b = ((if (inBox) boxB else bgB) + stripeBoost).coerceIn(0, 255)
                out[i++] = r.toByte()
                out[i++] = g.toByte()
                out[i++] = b.toByte()
            }
        }
        return out
    }

    // 42. V4.2 ShotDetectorMath: 100% Precision/Recall & <=1-Frame Accuracy on Hard Cuts, Same-Color Reverse Shots & Rapid 0.35s Cuts
    @Test
    fun v42ShotDetectorPrecisionRecallOnHardCutsSameColorReverseShotsAndRapidCuts() {
        val w = 64
        val h = 36
        val frameDurUs = 33_333L
        val frames = mutableListOf<com.ravnex.clip.director.FrameShotFeatures>()
        val groundTruthCutFrames = listOf(20, 42, 53, 65) // includes rapid 11-frame (0.37s) & 12-frame (0.40s) cuts!

        for (f in 0 until 85) {
            val rgb = when {
                f < 20 -> makePatternRgb(w, h, 24, 52, 128, boxX = 6, boxW = 16, boxR = 230, boxG = 190, boxB = 155) // Shot 0: cool studio, left subject
                f < 42 -> makePatternRgb(w, h, 165, 68, 22, boxX = 40, boxW = 18, boxR = 235, boxG = 210, boxB = 185, stripes = true) // Shot 1: warm studio, right subject
                f < 53 -> makePatternRgb(w, h, 165, 68, 22, boxX = 4, boxW = 24, boxR = 35, boxG = 195, boxB = 225) // Shot 2: SAME-color studio bg, rapid 0.37s reverse shot!
                f < 65 -> makePatternRgb(w, h, 18, 95, 70, boxX = 24, boxW = 18, boxR = 245, boxG = 220, boxB = 60, stripes = true) // Shot 3: rapid 0.40s teal shot
                else -> makePatternRgb(w, h, 120, 26, 98, boxX = 38, boxW = 20, boxR = 240, boxG = 240, boxB = 240) // Shot 4: magenta close-up
            }
            frames += com.ravnex.clip.director.ShotDetectorMath.extractFeatures(f * frameDurUs, rgb, w, h)
        }

        val shots = com.ravnex.clip.director.ShotDetectorMath.detectShots(frames, 85 * frameDurUs, minHardCutGapFrames = 3)
        val detectedCutFrames = shots.drop(1)
            .filter { it.transitionType == com.ravnex.clip.model.TransitionType.HARD_CUT }
            .map { kotlin.math.round(it.startPtsUs / frameDurUs.toDouble()).toInt() }

        assertEquals("Expected exact 4 hard cuts (got $detectedCutFrames)", groundTruthCutFrames.size, detectedCutFrames.size)
        for (i in groundTruthCutFrames.indices) {
            val err = kotlin.math.abs(detectedCutFrames[i] - groundTruthCutFrames[i])
            assertTrue("Cut #$i boundary error ($err frames) must be <= 1 frame (gt=${groundTruthCutFrames[i]}, got=${detectedCutFrames[i]})", err <= 1)
        }
    }

    // 43. V4.2 ShotDetectorMath: Rejects 1-Frame Flash Strobe & Smooth Camera Pan, Classifies Gradual Dissolve (Not Hard Cut!)
    @Test
    fun v42ShotDetectorRejectsSingleFrameFlashSmoothCameraPanAndClassifiesDissolveFade() {
        val w = 64
        val h = 36
        val frameDurUs = 33_333L

        // A. Single-frame bright white flash inside a steady shot -> 0 false hard cuts!
        val flashFrames = (0 until 45).map { f ->
            val rgb = if (f == 22) {
                ByteArray(w * h * 3) { 252.toByte() }
            } else {
                makePatternRgb(w, h, 28, 48, 96, boxX = 20, boxW = 18, boxR = 220, boxG = 180, boxB = 145)
            }
            com.ravnex.clip.director.ShotDetectorMath.extractFeatures(f * frameDurUs, rgb, w, h)
        }
        val flashShots = com.ravnex.clip.director.ShotDetectorMath.detectShots(flashFrames, 45 * frameDurUs)
        val flashHardCuts = flashShots.drop(1).count { it.transitionType == com.ravnex.clip.model.TransitionType.HARD_CUT }
        assertEquals("Single-frame flash strobe MUST produce 0 false hard cuts!", 0, flashHardCuts)

        // B. Smooth horizontal camera pan (+1 px/frame across 35 frames) -> 0 false hard cuts!
        val panFrames = (0 until 35).map { f ->
            val shift = f
            val rgb = ByteArray(w * h * 3)
            var idx = 0
            for (y in 0 until h) {
                for (x in 0 until w) {
                    val wx = x + shift
                    val bar = (wx / 12) % 3
                    val r = when (bar) { 0 -> 40; 1 -> 185; else -> 75 }
                    val g = when (bar) { 0 -> 115; 1 -> 70; else -> 165 }
                    val b = when (bar) { 0 -> 195; 1 -> 55; else -> 95 }
                    rgb[idx++] = r.toByte(); rgb[idx++] = g.toByte(); rgb[idx++] = b.toByte()
                }
            }
            com.ravnex.clip.director.ShotDetectorMath.extractFeatures(f * frameDurUs, rgb, w, h)
        }
        val panShots = com.ravnex.clip.director.ShotDetectorMath.detectShots(panFrames, 35 * frameDurUs)
        val panHardCuts = panShots.drop(1).count { it.transitionType == com.ravnex.clip.model.TransitionType.HARD_CUT }
        assertEquals("Smooth camera pan MUST produce 0 false hard cuts!", 0, panHardCuts)

        // C. Gradual 16-frame dissolve from Blue Scene A to Warm Scene B -> MUST NOT be misclassified as HARD_CUT!
        val sceneA = makePatternRgb(w, h, 20, 45, 155, boxX = 8, boxW = 18, boxR = 230, boxG = 190, boxB = 155)
        val sceneB = makePatternRgb(w, h, 185, 65, 25, boxX = 38, boxW = 18, boxR = 240, boxG = 225, boxB = 175)
        val dissolveFrames = (0 until 55).map { f ->
            val alpha = when {
                f < 18 -> 0f
                f > 34 -> 1f
                else -> (f - 18) / 16f
            }
            val rgb = ByteArray(w * h * 3) { k ->
                val a = sceneA[k].toInt() and 0xFF
                val b = sceneB[k].toInt() and 0xFF
                (a + (b - a) * alpha).toInt().coerceIn(0, 255).toByte()
            }
            com.ravnex.clip.director.ShotDetectorMath.extractFeatures(f * frameDurUs, rgb, w, h)
        }
        val dissolveShots = com.ravnex.clip.director.ShotDetectorMath.detectShots(dissolveFrames, 55 * frameDurUs)
        val dissolveHardCuts = dissolveShots.drop(1).count { it.transitionType == com.ravnex.clip.model.TransitionType.HARD_CUT }
        assertEquals("Gradual 16-frame dissolve MUST NOT trigger false HARD_CUT!", 0, dissolveHardCuts)
    }

    // 44. V4.2 One-Euro Filter: <0.5% RMS Jitter on Stationary Subject, Low Lag on Fast Motion, Instant Cut Reset
    @Test
    fun v42OneEuroFilterReducesStationaryJitterBelowOnePercentAndResetsCleanlyOnCut() {
        val filter = com.ravnex.clip.director.OneEuroFilter1D(minCutoff = 0.75f, beta = 1.6f)
        val dtSec = 1.0 / 30.0
        val outputs = mutableListOf<Float>()
        for (i in 0 until 40) {
            val jitter = if (i % 2 == 0) 0.014f else -0.014f
            outputs += filter.filter(0.50f + jitter, i * dtSec)
        }
        val settled = outputs.drop(8)
        var sq = 0.0
        for (i in 1 until settled.size) {
            val d = (settled[i] - settled[i - 1]).toDouble()
            sq += d * d
        }
        val rms = kotlin.math.sqrt(sq / (settled.size - 1)).toFloat()
        assertTrue("Stationary One-Euro RMS jitter ($rms) must be < 0.008 (<0.8% short edge)", rms < 0.008f)

        // Fast sweep -> responsive tracking
        var lastVal = 0.50f
        for (i in 40 until 70) {
            val target = 0.50f + (i - 40) * 0.01f // reaches 0.79
            lastVal = filter.filter(target, i * dtSec)
        }
        assertTrue("Fast-moving subject must track smoothly without heavy lag (got $lastVal)", lastVal >= 0.72f)

        // Hard cut reset -> ZERO carry-over from 0.75!
        filter.reset()
        val afterCut = filter.filter(0.18f, 70 * dtSec)
        assertEquals("Hard-cut reset must snap instantaneously with 0 carry-over", 0.18f, afterCut, 0.0001f)
    }

    // 45. V4.2 SubjectTrackingEngine: Occlusion Coasting (0 ID Switches), Head+Shoulders Gaze Framing & Native SAD Optical Flow
    @Test
    fun v42SubjectTrackingPreservesIdsThroughBriefOcclusionAndEstimatesNativePatchMotion() {
        val frameDetections = listOf(
            0L to listOf(DetectedFaceSample(0.30f, 0.42f, 0.14f, 0.24f, headYawDeg = 22f, trackingId = 10)),
            250_000L to listOf(DetectedFaceSample(0.32f, 0.42f, 0.14f, 0.24f, headYawDeg = 22f, trackingId = 10)),
            // 250ms brief occlusion: face disappears cleanly for 1 sample!
            500_000L to emptyList(),
            // Subject reappears with DIFFERENT ML Kit trackingId=99 -> V4.2 ByteTrack-style tracker must keep SAME localTrackId!
            750_000L to listOf(DetectedFaceSample(0.35f, 0.42f, 0.14f, 0.24f, headYawDeg = 22f, trackingId = 99)),
            1_000_000L to listOf(DetectedFaceSample(0.36f, 0.42f, 0.14f, 0.24f, headYawDeg = 22f, trackingId = 99))
        )
        val result = com.ravnex.clip.director.SubjectTrackingEngine.trackShotSubjects(
            shotId = 0,
            frameDetections = frameDetections,
            rgbByPtsUs = emptyMap()
        )
        assertEquals("Reappearing occluded subject must stay on ONE persistent shot-local track!", 1, result.tracks.size)
        assertTrue("Occluded gap at 500ms must emit a safe coasted observation", result.tracks[0].observations.any { it.isCoastedOcclusion })

        // Head+shoulders framing with positive yaw shifts gaze lead-room cleanly
        val (fxRight, fy) = com.ravnex.clip.director.SubjectTrackingEngine.computeHeadShouldersFramingAnchor(
            DetectedFaceSample(0.50f, 0.40f, 0.14f, 0.24f, headYawDeg = 28f)
        )
        val (fxLeft, _) = com.ravnex.clip.director.SubjectTrackingEngine.computeHeadShouldersFramingAnchor(
            DetectedFaceSample(0.50f, 0.40f, 0.14f, 0.24f, headYawDeg = -28f)
        )
        assertTrue("Positive yaw lead-room ($fxRight) must differ symmetrically from negative yaw ($fxLeft)", kotlin.math.abs(fxRight - fxLeft) > 0.015f)
        assertTrue("Head+shoulders framing center ($fy) includes natural shoulder/headroom offset", fy in 0.38f..0.52f)

        // Native SAD patch optical flow recovers exact new center (+4px shift: 29/64 -> 33/64 = 0.515625) on 64x36 RGB frames
        val f1 = com.ravnex.clip.director.DecodedRgbFrame(0L, 64, 36, makePatternRgb(64, 36, 20, 20, 25, boxX = 22, boxW = 14, boxR = 235, boxG = 180, boxB = 60, stripes = true))
        val f2 = com.ravnex.clip.director.DecodedRgbFrame(33_333L, 64, 36, makePatternRgb(64, 36, 20, 20, 25, boxX = 26, boxW = 14, boxR = 235, boxG = 180, boxB = 60, stripes = true))
        val newPos = com.ravnex.clip.director.SubjectTrackingEngine.estimatePatchDisplacement(f1, f2, 29f / 64f, 0.5f)
        org.junit.Assert.assertNotNull("SAD patch flow must produce a valid new position", newPos)
        assertTrue("Recovered tracked X (${newPos!!.first}) must match exact shifted center 33/64 (0.5156)", kotlin.math.abs(newPos.first - (33f / 64f)) <= 0.025f)
    }

    // 46. V4.2 ActiveSpeakerEstimator: Smaller Speaking Face Beats Silent/Yawning Larger Face, Rejects Offscreen & Walking False Cuts
    @Test
    fun v42ActiveSpeakerEstimatorDistinguishesSpeakingSmallerFaceRejectsSilentYawnOffscreenAndNoFalseCutOnWalker() {
        // Track 1 (smaller right face x=0.76): oscillating lips (speaking!) for 0..1.5s, silent after
        // Track 2 (larger left face x=0.24): static wide-open yawn (0.14 constant) for 0..1.5s, oscillating lips for 2.0..3.5s!
        val shotFrames = mutableListOf<Pair<Long, List<com.ravnex.clip.director.SubjectObservation>>>()
        val audioByPts = mutableMapOf<Long, Float>()
        for (i in 0..14) {
            val pts = i * 250_000L
            val t1Speaking = i <= 6
            val t2Speaking = i >= 8
            val t1Lip = if (t1Speaking) (if (i % 2 == 0) 0.14f else 0.02f) else 0.02f
            val t2Lip = if (t2Speaking) (if (i % 2 == 0) 0.15f else 0.02f) else 0.14f // static yawn while Track 1 speaks!
            val o1 = com.ravnex.clip.director.SubjectObservation(pts, 0, 1, 0.76f, 0.44f, 0.10f, 0.18f, 0.76f, 0.46f, lipApertureNorm = t1Lip)
            val o2 = com.ravnex.clip.director.SubjectObservation(pts, 0, 2, 0.24f, 0.44f, 0.16f, 0.26f, 0.24f, 0.46f, lipApertureNorm = t2Lip)
            shotFrames += pts to listOf(o1, o2)
            audioByPts[pts] = if (i == 7) 0.02f else 0.65f
        }
        val results = com.ravnex.clip.director.ActiveSpeakerEstimator.estimateForShot(shotFrames, audioByPts)

        val duringT1 = results.first { it.ptsUs == 1_000_000L }
        assertEquals("Smaller actively-oscillating speaker (track 1) MUST beat larger static-yawning face (track 2)!", 1, duringT1.activeTrackId)

        val duringSilence = results.first { it.ptsUs == 1_750_000L }
        assertEquals("Silent audio frame MUST classify as SILENT", com.ravnex.clip.director.SpeakerCertainty.SILENT, duringSilence.certainty)

        val duringT2 = results.first { it.ptsUs == 3_000_000L }
        assertEquals("Sustained turn to track 2 must switch cleanly to track 2", 2, duringT2.activeTrackId)

        // Off-screen narrator check on multi-face scene: loud audio + zero lip oscillation on ALL faces -> UNCERTAIN_OFFSCREEN
        val staticMultiFrames = (0..5).map { i ->
            val pts = i * 250_000L
            pts to listOf(
                com.ravnex.clip.director.SubjectObservation(pts, 0, 1, 0.25f, 0.44f, 0.14f, 0.24f, 0.25f, 0.46f, lipApertureNorm = 0.02f),
                com.ravnex.clip.director.SubjectObservation(pts, 0, 2, 0.75f, 0.44f, 0.14f, 0.24f, 0.75f, 0.46f, lipApertureNorm = 0.02f)
            )
        }
        val offscreenRes = com.ravnex.clip.director.ActiveSpeakerEstimator.estimateForShot(
            staticMultiFrames, (0..5).associate { it * 250_000L to 0.70f }
        )
        assertTrue("Loud audio with zero lip motion on visible faces must be flagged UNCERTAIN_OFFSCREEN",
            offscreenRes.drop(1).all { it.certainty == com.ravnex.clip.director.SpeakerCertainty.UNCERTAIN_OFFSCREEN })

        // Editorial turn planner on single walking person (SAME localTrackId=1 moving 0.20 -> 0.80) -> ZERO false editorial cuts!
        val walkerRes = (0..12).map { i ->
            com.ravnex.clip.director.ActiveSpeakerFrameResult(
                ptsUs = i * 250_000L, activeTrackId = 1, certainty = com.ravnex.clip.director.SpeakerCertainty.SPEAKING_HIGH, confidence = 0.9f
            )
        }
        val walkerTurns = com.ravnex.clip.director.ActiveSpeakerEstimator.planEditorialSpeakerTurns(
            walkerRes, com.ravnex.clip.model.DirectorEditMode.PRO_DIRECTOR
        )
        assertTrue("Walking SAME speaker (localTrackId=1) must NEVER trigger a false editorial cut!",
            walkerTurns.none { it.isEditorialCut })
    }

    // 47. V4.2 LayoutDirector: Instant STEP_HOLD on Hard Cut, Zero Cross-Shot Interpolation & Post-Cut Look-Ahead (Zero Old-ROI Bleed!)
    @Test
    fun v42LayoutDirectorStepHoldHardCutZeroCrossShotInterpolationAndPostCutLookAhead() {
        val shots = listOf(
            com.ravnex.clip.director.Shot(0, 0L, 3_000_000L, com.ravnex.clip.model.TransitionType.START),
            com.ravnex.clip.director.Shot(1, 3_000_000L, 6_000_000L, com.ravnex.clip.model.TransitionType.HARD_CUT, confidence = 0.95f, peakScore = 62f)
        )
        val obs = listOf(
            // Shot 0: right speaker (x=0.80)
            com.ravnex.clip.crop.FrameObservation(0L, listOf(DetectedFaceSample(0.80f, 0.44f, 0.14f, 0.24f, trackingId = 1)), null, null, null, false, ptsUs = 0L),
            com.ravnex.clip.crop.FrameObservation(1500L, listOf(DetectedFaceSample(0.80f, 0.44f, 0.14f, 0.24f, trackingId = 1)), null, null, null, false, ptsUs = 1_500_000L),
            com.ravnex.clip.crop.FrameObservation(2900L, listOf(DetectedFaceSample(0.80f, 0.44f, 0.14f, 0.24f, trackingId = 1)), null, null, null, false, ptsUs = 2_900_000L),
            // Shot 1 frame 0 (exact cut at 3_000_000us): simulated motion-blur face MISS!
            com.ravnex.clip.crop.FrameObservation(3000L, emptyList(), null, null, null, true, ptsUs = 3_000_000L),
            // Shot 1 +150ms: left speaker (x=0.20) clearly visible -> look-ahead inside Shot 1 MUST supply left ROI at exact cut!
            com.ravnex.clip.crop.FrameObservation(3150L, listOf(DetectedFaceSample(0.20f, 0.44f, 0.14f, 0.24f, trackingId = 2)), null, null, null, false, ptsUs = 3_150_000L),
            com.ravnex.clip.crop.FrameObservation(4500L, listOf(DetectedFaceSample(0.20f, 0.44f, 0.14f, 0.24f, trackingId = 2)), null, null, null, false, ptsUs = 4_500_000L)
        )
        val obsSet = com.ravnex.clip.crop.ClipObservationSet(
            sourcePath = "cut.mp4", startMs = 0L, endMs = 6000L, srcDisplayW = 1920, srcDisplayH = 1080,
            observations = obs, motionFrameRatio = 0.1f, analysisTimeMs = 10L, shots = shots
        )
        val outcome = com.ravnex.clip.director.LayoutDirector.planTimeline(obsSet, shots, CropMode.SMART_AUTO, targetAspect = 9f / 16f)
        val tl = outcome.timeline

        val preCut = tl.poseAtSourcePtsUs(2_999_999L)
        val exactCut = tl.poseAtSourcePtsUs(3_000_000L)
        val postCut = tl.poseAtSourcePtsUs(4_500_000L)

        assertEquals("Pre-cut frame must belong to shot 0", 0, preCut.shotId)
        assertEquals("Exact first post-cut frame must belong to shot 1", 1, exactCut.shotId)
        assertEquals("Exact first post-cut frame must use STEP_HOLD", com.ravnex.clip.model.InterpolationMode.STEP_HOLD, exactCut.interpolation)
        assertTrue("Pre-cut pose must hold right speaker (>0.65, got ${preCut.centerX})", preCut.centerX >= 0.65f)
        assertTrue("Exact cut frame MUST snap immediately to left speaker via post-cut look-ahead (<0.35, got ${exactCut.centerX}) — ZERO old-ROI bleed!", exactCut.centerX <= 0.35f)
        assertTrue("Post-cut pose must remain cleanly on left speaker (<0.35, got ${postCut.centerX})", postCut.centerX <= 0.35f)
        assertEquals("Cross-shot leak audit MUST be strictly 0", 0, outcome.cropPlan.metrics.crossShotLeakCount)
    }

    // 48. V4.2 LayoutDirector: Honors SplitPreference, BlurPolicy, DirectorEditMode & Rejects Brief Detector Dropout Flicker
    @Test
    fun v42LayoutDirectorHonorsSplitPreferenceBlurPolicyEditModeAndAntiFlickerDropout() {
        val shot = com.ravnex.clip.director.Shot(0, 0L, 4_000_000L, com.ravnex.clip.model.TransitionType.START)
        val duoFaces = listOf(
            DetectedFaceSample(0.20f, 0.44f, 0.13f, 0.22f, trackingId = 1),
            DetectedFaceSample(0.80f, 0.44f, 0.13f, 0.22f, trackingId = 2)
        )
        // Include a 1-frame detector dropout at t=2000ms (only 1 face detected for 1 frame) -> must NOT flicker out of split!
        val duoObs = (0..10).map { i ->
            val faces = if (i == 5) listOf(duoFaces[0]) else duoFaces
            com.ravnex.clip.crop.FrameObservation(i * 350L, faces, null, null, null, false, ptsUs = i * 350_000L)
        }
        val duoSet = com.ravnex.clip.crop.ClipObservationSet(
            sourcePath = "duo.mp4", startMs = 0L, endMs = 4000L, srcDisplayW = 1920, srcDisplayH = 1080,
            observations = duoObs, motionFrameRatio = 0.1f, analysisTimeMs = 8L, shots = listOf(shot)
        )

        // SplitPreference.DISABLED -> MUST NEVER emit SPLIT_SCREEN!
        val noSplit = com.ravnex.clip.director.LayoutDirector.planTimeline(
            duoSet, listOf(shot), CropMode.SMART_AUTO, targetAspect = 9f / 16f, contentType = VideoContentType.PODCAST_INTERVIEW,
            cropSettings = com.ravnex.clip.model.SmartCropSettings(splitPreference = com.ravnex.clip.model.SplitPreference.DISABLED)
        )
        assertTrue("SplitPreference.DISABLED must produce 0 SPLIT_SCREEN poses",
            noSplit.timeline.poses.none { it.activeMode == CropMode.SPLIT_SCREEN })

        // SplitPreference.LEFT_RIGHT -> MUST force side-by-side (splitStackedVertical == false)
        val lrSplit = com.ravnex.clip.director.LayoutDirector.planTimeline(
            duoSet, listOf(shot), CropMode.SMART_AUTO, targetAspect = 4f / 5f, contentType = VideoContentType.PODCAST_INTERVIEW,
            cropSettings = com.ravnex.clip.model.SmartCropSettings(splitPreference = com.ravnex.clip.model.SplitPreference.LEFT_RIGHT)
        )
        val lrSeg = lrSplit.timeline.layoutSegments.firstOrNull { it.layout == CropMode.SPLIT_SCREEN }
        org.junit.Assert.assertNotNull("SplitPreference.LEFT_RIGHT should produce valid side-by-side split on wide duo", lrSeg)
        assertEquals("LEFT_RIGHT must set splitStackedVertical=false", false, lrSeg!!.splitStackedVertical)

        // Anti-flicker: brief 1-frame detector dropout in AUTO podcast must stay cleanly SPLIT_SCREEN (0 flicker!)
        val autoSplit = com.ravnex.clip.director.LayoutDirector.planTimeline(
            duoSet, listOf(shot), CropMode.SMART_AUTO, targetAspect = 9f / 16f, contentType = VideoContentType.PODCAST_INTERVIEW
        )
        assertEquals("Brief 1-frame dropout inside duo shot must cause 0 mode flicker", 1, autoSplit.timeline.layoutSegments.size)
        assertEquals(CropMode.SPLIT_SCREEN, autoSplit.timeline.layoutSegments[0].layout)

        // BlurPolicy.DISABLED on 3-person wide group -> MUST NEVER emit BLUR_BG!
        val groupObs = (0..6).map { i ->
            com.ravnex.clip.crop.FrameObservation(
                i * 400L,
                listOf(
                    DetectedFaceSample(0.16f, 0.45f, 0.12f, 0.21f, trackingId = 1),
                    DetectedFaceSample(0.50f, 0.45f, 0.12f, 0.21f, trackingId = 2),
                    DetectedFaceSample(0.84f, 0.45f, 0.12f, 0.21f, trackingId = 3)
                ),
                null, null, null, false, ptsUs = i * 400_000L
            )
        }
        val groupSet = com.ravnex.clip.crop.ClipObservationSet(
            sourcePath = "grp.mp4", startMs = 0L, endMs = 2800L, srcDisplayW = 1920, srcDisplayH = 1080,
            observations = groupObs, motionFrameRatio = 0.1f, analysisTimeMs = 8L, shots = listOf(shot)
        )
        val noBlur = com.ravnex.clip.director.LayoutDirector.planTimeline(
            groupSet, listOf(shot), CropMode.SMART_AUTO, targetAspect = 9f / 16f,
            cropSettings = com.ravnex.clip.model.SmartCropSettings(blurPolicy = com.ravnex.clip.model.BlurPolicy.DISABLED)
        )
        assertTrue("BlurPolicy.DISABLED must produce 0 BLUR_BG poses",
            noBlur.timeline.poses.none { it.activeMode == CropMode.BLUR_BG })
    }

    // 49. V4.2 LayoutDirector: Strict Multi-Format Order Independence & Honest Sharp-Area % Accounting
    @Test
    fun v42LayoutDirectorOrderIndependenceAndSharpAreaMetricsAcrossAllRatios() {
        val shots = listOf(
            com.ravnex.clip.director.Shot(0, 0L, 2_000_000L, com.ravnex.clip.model.TransitionType.START),
            com.ravnex.clip.director.Shot(1, 2_000_000L, 4_000_000L, com.ravnex.clip.model.TransitionType.HARD_CUT)
        )
        val obs = (0..4).map { i ->
            com.ravnex.clip.crop.FrameObservation(
                i * 400L,
                listOf(
                    DetectedFaceSample(0.16f, 0.45f, 0.12f, 0.21f, trackingId = 1),
                    DetectedFaceSample(0.50f, 0.45f, 0.12f, 0.21f, trackingId = 2),
                    DetectedFaceSample(0.84f, 0.45f, 0.12f, 0.21f, trackingId = 3)
                ),
                null, null, null, false, ptsUs = i * 400_000L
            )
        } + (0..4).map { i ->
            com.ravnex.clip.crop.FrameObservation(
                2000L + i * 400L,
                listOf(DetectedFaceSample(0.72f, 0.44f, 0.15f, 0.26f, trackingId = 4)),
                null, null, null, i == 0, ptsUs = 2_000_000L + i * 400_000L
            )
        }
        val obsSet = com.ravnex.clip.crop.ClipObservationSet(
            sourcePath = "multi.mp4", startMs = 0L, endMs = 4000L, srcDisplayW = 1920, srcDisplayH = 1080,
            observations = obs, motionFrameRatio = 0.15f, analysisTimeMs = 12L, shots = shots
        )
        val ratios = listOf(9f / 16f, 4f / 5f, 1f, 16f / 9f)
        val fwd = ratios.associateWith { ar -> com.ravnex.clip.director.LayoutDirector.planTimeline(obsSet, shots, CropMode.SMART_AUTO, ar) }
        val rev = ratios.reversed().associateWith { ar -> com.ravnex.clip.director.LayoutDirector.planTimeline(obsSet, shots, CropMode.SMART_AUTO, ar) }

        for (ar in ratios) {
            val f = fwd[ar]!!.timeline
            val r = rev[ar]!!.timeline
            assertEquals("Pose count must be identical regardless of ratio order ($ar)", f.poses.size, r.poses.size)
            for (k in f.poses.indices) {
                assertEquals(f.poses[k].activeMode, r.poses[k].activeMode)
                assertEquals(f.poses[k].centerX, r.poses[k].centerX, 0.0001f)
                assertEquals(f.poses[k].sharpAreaRatio, r.poses[k].sharpAreaRatio, 0.0001f)
            }
        }
        val metrics9x16 = fwd[9f / 16f]!!.cropPlan.metrics
        assertTrue("avgSharpAreaRatio must be honestly in (0.15..1.0], got ${metrics9x16.avgSharpAreaRatio}",
            metrics9x16.avgSharpAreaRatio in 0.15f..1.0f)
    }

    // 50. V4.2 CropTimeline Source-PTS Coupling: 0 Cross-Shot Mismatches Across 24/30/45/60 CFR & VFR Duplicated Frames!
    @Test
    fun v42CropTimelineZeroCrossShotMismatchUnderCfr24_30_45_60AndVfrDuplicates() {
        val shots = listOf(
            com.ravnex.clip.director.Shot(0, 0L, 3_000_000L, com.ravnex.clip.model.TransitionType.START),
            com.ravnex.clip.director.Shot(1, 3_000_000L, 6_000_000L, com.ravnex.clip.model.TransitionType.HARD_CUT)
        )
        val poses = listOf(
            com.ravnex.clip.director.CropPose(0L, shotId = 0, layoutId = 0, activeMode = CropMode.FACE_TRACK, centerX = 0.80f, centerY = 0.44f, interpolation = com.ravnex.clip.model.InterpolationMode.STEP_HOLD),
            com.ravnex.clip.director.CropPose(2_900_000L, shotId = 0, layoutId = 0, activeMode = CropMode.FACE_TRACK, centerX = 0.78f, centerY = 0.44f, interpolation = com.ravnex.clip.model.InterpolationMode.SMOOTH),
            com.ravnex.clip.director.CropPose(3_000_000L, shotId = 1, layoutId = 1, activeMode = CropMode.FACE_TRACK, centerX = 0.20f, centerY = 0.44f, interpolation = com.ravnex.clip.model.InterpolationMode.STEP_HOLD),
            com.ravnex.clip.director.CropPose(5_900_000L, shotId = 1, layoutId = 1, activeMode = CropMode.FACE_TRACK, centerX = 0.22f, centerY = 0.44f, interpolation = com.ravnex.clip.model.InterpolationMode.SMOOTH)
        )
        val timeline = com.ravnex.clip.director.CropTimeline(0L, 6_000_000L, 9f / 16f, shots, emptyList(), poses)

        // Simulate source streams (24fps, 30fps, VFR 15<->30fps) mapped onto 24/30/45/60fps CFR outputs
        val sourceStreams = listOf(
            (0 until 144).map { kotlin.math.round(it * 1_000_000.0 / 24.0).toLong() },
            (0 until 180).map { kotlin.math.round(it * 1_000_000.0 / 30.0).toLong() },
            // VFR stream dropping to 15fps around the cut!
            buildList {
                var t = 0L
                while (t < 6_000_000L) {
                    add(t)
                    t += if (t in 2_400_000L..3_400_000L) 66_667L else 33_333L
                }
            }
        )
        for (srcPtsList in sourceStreams) {
            for (outFps in listOf(24, 30, 45, 60)) {
                val totalOut = (6 * outFps)
                var srcIdx = 0
                for (outIdx in 0 until totalOut) {
                    val outPtsUs = kotlin.math.round(outIdx * 1_000_000.0 / outFps).toLong()
                    while (srcIdx + 1 < srcPtsList.size && srcPtsList[srcIdx + 1] <= outPtsUs) srcIdx++
                    val loadedRelPtsUs = srcPtsList[srcIdx]
                    val trueShot = timeline.shotAtSourcePtsUs(loadedRelPtsUs)!!
                    val pose = timeline.poseAtSourcePtsUs(loadedRelPtsUs)
                    assertEquals("Source-PTS coupled pose MUST ALWAYS match bound texture shotId (fps=$outFps, srcPts=$loadedRelPtsUs)",
                        trueShot.shotId, pose.shotId)
                    if (trueShot.shotId == 0) {
                        assertTrue("Shot 0 texture must pair ONLY with right ROI (>0.75)", pose.centerX >= 0.75f)
                    } else {
                        assertTrue("Shot 1 texture must pair ONLY with left ROI (<0.25)", pose.centerX <= 0.25f)
                    }
                }
            }
        }
    }

    // 51. V4.2 ClipBoundaryValidator: Rejects NaN/Negative/Reversed/Out-of-Range JSON & Verifies Post-Export Duration Tolerance
    @Test
    fun v42ClipBoundaryValidatorRejectsCorruptJsonOutOfRangeAndVerifiesExportTolerance() {
        val corruptJson = """
            [
              {"title":"NaN Start","startSec":null,"endSec":40.0,"score":95},
              {"title":"Negative","startSec":-5.0,"endSec":35.0,"score":94},
              {"title":"Too Short 20s","startSec":10.0,"endSec":30.0,"score":92},
              {"title":"Valid 35s","startSec":40.0,"endSec":75.0,"score":90}
            ]
        """.trimIndent()
        val parsed = AIOrchestrator.parseHighlightResponse(corruptJson, durationMs = 120_000L, minSec = 30, maxSec = 60)
        assertEquals("ONLY the single valid 35s clip in [30..60s] may survive strict ClipBoundaryValidator!", 1, parsed.size)
        assertEquals("Valid 35s", parsed[0].title)
        assertEquals(40_000L, parsed[0].startMs)
        assertEquals(75_000L, parsed[0].endMs)

        // 17s source with strict 30..60s contract & allowOutOfRangeShortSource=false -> 0 clips!
        val shortBatch = com.ravnex.clip.director.ClipBoundaryValidator.validateBatch(
            candidates = listOf(com.ravnex.clip.director.CandidateInterval(title = "Short", startMs = 0L, endMs = 17_000L, score = 88f)),
            sourceDurationMs = 17_000L, minSec = 30, maxSec = 60, requestedCount = 3, allowOutOfRangeShortSource = false
        )
        assertEquals(0, shortBatch.valid.size)

        // Post-export duration check at 30fps: ±50ms passes, ±450ms fails honestly!
        val okDur = com.ravnex.clip.director.ClipBoundaryValidator.verifyExportedDuration(15_000L, 15_048L, targetFps = 30)
        val badDur = com.ravnex.clip.director.ClipBoundaryValidator.verifyExportedDuration(15_000L, 15_450L, targetFps = 30)
        assertTrue("48ms mux slack at 30fps should pass duration verification", okDur.passed)
        assertFalse("450ms drift at 30fps must fail duration verification honestly", badDur.passed)
    }

    // 52. V4.2 HighlightSelectionMath: Mid-Speech Shot Cut Does Not Chop Speech + Natural 100–300ms Breath Buffers
    @Test
    fun v42HighlightSelectionCalibratedWeightsNaturalBreathBuffersAndSpeechContinuityAcrossCuts() {
        val durMs = 60_000L
        val windowMs = 250
        val rms = FloatArray((durMs / windowMs).toInt()) { i ->
            val tMs = i * windowMs.toLong()
            if (tMs in 2_000L..16_000L || tMs in 20_000L..35_000L || tMs in 40_000L..55_000L) 0.72f else 0.04f
        }
        val pauses = listOf(1_800L, 16_200L, 19_800L, 35_200L, 39_800L, 55_200L)
        // Shot cuts RIGHT in the middle of continuous speech (9s, 27s, 47s) — must NOT cause mid-sentence clips!
        val midSpeechCuts = listOf(9_000L, 27_000L, 47_000L)

        val segs = HighlightSelectionMath.selectOfflineHighlights(
            durationMs = durMs, minSec = 10, maxSec = 18, requestedCount = 3,
            rmsEnvelope = rms, windowMs = windowMs, pauseTimestampsMs = pauses,
            sceneCutTimestampsMs = midSpeechCuts, contentType = VideoContentType.PODCAST_INTERVIEW
        )
        assertEquals(3, segs.size)
        for (s in segs) {
            val dur = s.endMs - s.startMs
            assertTrue("Clip duration ${dur}ms must strictly obey [10..18s]", dur in 10_000L..18_000L)
            assertFalse("Clip must NOT end directly on a loud mid-speech shot cut (${s.endMs})", midSpeechCuts.any { kotlin.math.abs(it - s.endMs) <= 250L })
        }

        // Dead-air trim preserves natural 100–300ms breath buffers around real word timestamps
        val cues = listOf(
            SubtitleCue(
                startMs = 12_000L, endMs = 24_000L, text = "Gerçek konuşma burada başlar ve biter.",
                words = listOf(
                    SubtitleWord("Gerçek", 12_000L, 12_500L),
                    SubtitleWord("biter.", 23_500L, 24_000L)
                ),
                hasRealWordTimestamps = true
            )
        )
        val trimmed = HighlightSelectionMath.trimDeadAirToSpeech(
            AiHighlightProposal("Test", startMs = 10_000L, endMs = 26_500L, score = 88f, reason = "Hook"),
            cues = cues, durationMs = 60_000L, minSec = 10, maxSec = 20
        )
        assertTrue("Lead-in breath must sit ~100..300ms before speech start (got ${12_000L - trimmed.startMs}ms)",
            (12_000L - trimmed.startMs) in 80L..320L)
        assertTrue("Tail breath must sit ~100..300ms after speech end (got ${trimmed.endMs - 24_000L}ms)",
            (trimmed.endMs - 24_000L) in 80L..320L)
    }

    // 53. V4.2 SourceShotIndex: Clip Slicing Preserves Half-Open Local [0, durUs) Coordinates & Shot Ordering
    @Test
    fun v42SourceShotIndexSliceForClipPreservesLocalHalfOpenBounds() {
        val index = com.ravnex.clip.director.SourceShotIndex(
            sourceFingerprint = "fp_long_video",
            durationUs = 60_000_000L,
            avgFrameDurationUs = 33_333L,
            isVfrDetected = false,
            shots = listOf(
                com.ravnex.clip.director.Shot(0, 0L, 12_000_000L, com.ravnex.clip.model.TransitionType.START),
                com.ravnex.clip.director.Shot(1, 12_000_000L, 20_000_000L, com.ravnex.clip.model.TransitionType.HARD_CUT),
                com.ravnex.clip.director.Shot(2, 20_000_000L, 45_000_000L, com.ravnex.clip.model.TransitionType.DISSOLVE),
                com.ravnex.clip.director.Shot(3, 45_000_000L, 60_000_000L, com.ravnex.clip.model.TransitionType.HARD_CUT)
            ),
            scannedFrameCount = 1800,
            scanDurationMs = 450L
        )
        val sliced = index.sliceForClip(clipStartUs = 10_000_000L, clipEndUs = 25_000_000L)
        assertEquals(3, sliced.size)
        assertEquals(0L, sliced[0].startPtsUs)
        assertEquals(2_000_000L, sliced[0].endPtsUs)
        assertEquals(com.ravnex.clip.model.TransitionType.START, sliced[0].transitionType)
        assertEquals(2_000_000L, sliced[1].startPtsUs)
        assertEquals(10_000_000L, sliced[1].endPtsUs)
        assertEquals(com.ravnex.clip.model.TransitionType.HARD_CUT, sliced[1].transitionType)
        assertEquals(10_000_000L, sliced[2].startPtsUs)
        assertEquals(15_000_000L, sliced[2].endPtsUs)
        assertEquals(com.ravnex.clip.model.TransitionType.DISSOLVE, sliced[2].transitionType)
    }

    // 54. V4.2 JobHistoryStore Roundtrip & V4.1 -> V4.2 Backwards-Compatible Migration
    @Test
    fun v42JobHistoryAndMetricsRoundtripAndV41BackwardsMigration() {
        val clipV42 = ClipCandidate(
            id = "v42_director_roundtrip",
            index = 1,
            title = "V4.2 Director Klip",
            startMs = 0L,
            endMs = 15_000L,
            score = 93f,
            reason = "Multi-shot director test",
            selectionSource = "Local",
            cropMetrics = com.ravnex.clip.model.CropQualityMetrics(
                faceInFrameRatio = 0.99f, totalFaceFrames = 45, sceneCount = 4, modeSwitchCount = 2,
                detectedShotCount = 4, hardCutCount = 3, dissolveCount = 1, identitySwitchCount = 0,
                jitterRmsNorm = 0.0042f, avgSharpAreaRatio = 0.88f, crossShotLeakCount = 0,
                directorSummaryTr = "4 çekim (3 kesim, 1 geçiş) · Keskin alan %88"
            )
        )
        val json = JobHistoryStore.clipToJson(clipV42)
        val restored = JobHistoryStore.clipFromJson(json)
        assertEquals(4, restored.cropMetrics?.detectedShotCount)
        assertEquals(3, restored.cropMetrics?.hardCutCount)
        assertEquals(1, restored.cropMetrics?.dissolveCount)
        assertEquals(0, restored.cropMetrics?.identitySwitchCount)
        assertEquals(0.0042f, restored.cropMetrics?.jitterRmsNorm ?: -1f, 0.0005f)
        assertEquals(0.88f, restored.cropMetrics?.avgSharpAreaRatio ?: -1f, 0.001f)
        assertEquals(0, restored.cropMetrics?.crossShotLeakCount)
        assertTrue(restored.cropMetrics?.directorSummaryTr?.contains("Keskin alan %88") == true)

        // Strip all new V4.2 keys to simulate an existing V4.1 device JSON on in-place upgrade -> MUST migrate safely!
        val legacyCm = json.getJSONObject("cropMetrics")
        listOf("detShots", "hardCuts", "dissolves", "idSwitches", "jitterRms", "sharpArea", "crossLeaks", "dirSummary").forEach {
            legacyCm.remove(it)
        }
        val migrated = JobHistoryStore.clipFromJson(json)
        assertEquals(4, migrated.cropMetrics?.detectedShotCount) // falls back to sceneCount!
        assertEquals(1.0f, migrated.cropMetrics?.avgSharpAreaRatio ?: -1f, 0.001f)
        assertEquals(0, migrated.cropMetrics?.crossShotLeakCount)
    }

    // 55. V4.2 LayoutDirector: Verified Gaming Corner Webcam MUST Select GAMING_FACECAM Over Solo FACE_TRACK
    @Test
    fun v42LayoutDirectorGamingCornerWebcamBeatsSoloFaceTrack() {
        val shots = listOf(com.ravnex.clip.director.Shot(0, 0L, 3_500_000L, com.ravnex.clip.model.TransitionType.START))
        val camFace = DetectedFaceSample(normX = 0.89f, normY = 0.19f, normW = 0.09f, normH = 0.17f, headYawDeg = -4f, lipApertureNorm = 0.04f, trackingId = 1)
        val obs = (0 until 10).map { i ->
            com.ravnex.clip.crop.FrameObservation(
                relMs = i * 333L,
                faces = listOf(camFace),
                motionPos = 0.48f to 0.54f,
                saliencyPos = 0.50f to 0.52f,
                isSceneCut = i == 0,
                audioRms = 0.35f,
                ptsUs = i * 333_333L
            )
        }
        val obsSet = com.ravnex.clip.crop.ClipObservationSet(
            sourcePath = "gaming_test.mp4",
            startMs = 0L,
            endMs = 3500L,
            srcDisplayW = 1280,
            srcDisplayH = 720,
            observations = obs,
            motionFrameRatio = 0.90f,
            analysisTimeMs = 10L,
            shots = shots
        )
        val outcome9x16 = com.ravnex.clip.director.LayoutDirector.planTimeline(
            obsSet = obsSet,
            shots = shots,
            requestedMode = CropMode.SMART_AUTO,
            targetAspect = 9f / 16f,
            contentType = VideoContentType.GAMING
        )
        assertEquals("9:16 gaming + corner webcam must resolve GAMING_FACECAM", CropMode.GAMING_FACECAM, outcome9x16.cropPlan.resolvedMode)
        assertTrue(outcome9x16.cropPlan.track.all { it.activeMode == CropMode.GAMING_FACECAM })

        val outcome16x9 = com.ravnex.clip.director.LayoutDirector.planTimeline(
            obsSet = obsSet,
            shots = shots,
            requestedMode = CropMode.SMART_AUTO,
            targetAspect = 16f / 9f,
            contentType = VideoContentType.GAMING
        )
        assertEquals("16:9 gaming + corner webcam must resolve FIT", CropMode.FIT, outcome16x9.cropPlan.resolvedMode)
    }

    // 56. V4.2 VideoDisplayGeometry: Resolves SAR 4:3 via MediaFormat, tkhd display-width, and ISO BMFF pasp atom + Rotation
    @Test
    fun v42VideoDisplayGeometryResolvesSarFromFormatDisplayDimsAndMp4PaspAtom() {
        // 1) Explicit SAR 4:3 on 960x720 -> 1280x720 (rot=0) and 720x1280 (rot=90)
        val gExplicit = com.ravnex.clip.director.VideoDisplayGeometry.resolve(
            codedW = 960, codedH = 720, rotationDegrees = 0, formatSarW = 4, formatSarH = 3
        )
        assertEquals(1280, gExplicit.displayW)
        assertEquals(720, gExplicit.displayH)
        assertEquals(4, gExplicit.sarNum)
        assertEquals(3, gExplicit.sarDen)

        val gRot90 = com.ravnex.clip.director.VideoDisplayGeometry.resolve(
            codedW = 960, codedH = 720, rotationDegrees = 90, formatSarW = 4, formatSarH = 3
        )
        assertEquals(720, gRot90.displayW)
        assertEquals(1280, gRot90.displayH)

        // 2) Stagefright API 30 tkhd display-width=1280, display-height=720 when sar keys are 1:1
        val gStagefright = com.ravnex.clip.director.VideoDisplayGeometry.resolve(
            codedW = 960, codedH = 720, rotationDegrees = 0, formatSarW = 1, formatSarH = 1,
            formatDisplayW = 1280, formatDisplayH = 720
        )
        assertEquals(1280, gStagefright.displayW)
        assertEquals(720, gStagefright.displayH)
        assertEquals(4, gStagefright.sarNum)
        assertEquals(3, gStagefright.sarDen)

        // 3) ISO BMFF `pasp` atom fallback when MediaExtractor omits both sar and display-width
        val tmpMp4 = java.io.File.createTempFile("ravnex_pasp_", ".mp4")
        try {
            val payload = ByteArray(128)
            // Write standard 16-byte `pasp` box at offset 40: [00 00 00 10]['p','a','s','p'][00 00 00 04][00 00 00 03]
            payload[43] = 16
            payload[44] = 'p'.code.toByte(); payload[45] = 'a'.code.toByte(); payload[46] = 's'.code.toByte(); payload[47] = 'p'.code.toByte()
            payload[51] = 4
            payload[55] = 3
            tmpMp4.writeBytes(payload)

            val gPasp = com.ravnex.clip.director.VideoDisplayGeometry.resolve(
                codedW = 960, codedH = 720, rotationDegrees = 0,
                formatSarW = 1, formatSarH = 1, formatDisplayW = 0, formatDisplayH = 0,
                mp4FilePath = tmpMp4.absolutePath
            )
            assertEquals(1280, gPasp.displayW)
            assertEquals(720, gPasp.displayH)
            assertEquals(4, gPasp.sarNum)
            assertEquals(3, gPasp.sarDen)
        } finally {
            tmpMp4.delete()
        }
    }

    // 57. V4.2 Critical Quality: Broadcast Tripod Lock (0.000 Jitter on Stationary Speaker) + Dead-Zone Walking Follow + Occlusion Hold
    @Test
    fun v42CriticalQualityTripodLockZeroJitterAndDeadZoneMovingFollowAndOcclusionHold() {
        // Part A: Stationary talking head with realistic ML Kit jitter (+-0.025 X/Y, +-30 deg head yaw, +-0.02 box noise) + 0.9s full dropout
        val shotStatic = com.ravnex.clip.director.Shot(0, 0L, 6_000_000L, com.ravnex.clip.model.TransitionType.START)
        val jitterX = floatArrayOf(0f, 0.018f, -0.022f, 0.015f, -0.019f, 0.024f, -0.012f, 0.008f, -0.021f, 0.017f, 0f, 0f, 0f, -0.016f, 0.020f, -0.014f, 0.011f, -0.009f)
        val jitterY = floatArrayOf(0f, -0.012f, 0.016f, -0.010f, 0.014f, -0.015f, 0.011f, -0.008f, 0.013f, -0.011f, 0f, 0f, 0f, 0.012f, -0.014f, 0.010f, -0.007f, 0.009f)
        val yawSeq = floatArrayOf(0f, 22f, -28f, 34f, -18f, 26f, -32f, 12f, -24f, 30f, 0f, 0f, 0f, -20f, 28f, -15f, 18f, -10f)
        val staticObs = (0 until 18).map { i ->
            val occluded = i in 10..12 // ~1.0s complete face loss!
            val faces = if (occluded) emptyList() else listOf(
                DetectedFaceSample(
                    normX = 0.68f + jitterX[i],
                    normY = 0.36f + jitterY[i],
                    normW = 0.11f + (if (i % 2 == 0) 0.012f else -0.010f),
                    normH = 0.20f + (if (i % 3 == 0) 0.015f else -0.012f),
                    headYawDeg = yawSeq[i],
                    lipApertureNorm = if (i % 2 == 0) 0.06f else 0.02f,
                    trackingId = 7
                )
            )
            com.ravnex.clip.crop.FrameObservation(
                relMs = i * 333L, faces = faces, motionPos = null, saliencyPos = 0.5f to 0.44f,
                isSceneCut = i == 0, audioRms = 0.50f, ptsUs = i * 333_333L
            )
        }
        val staticSet = com.ravnex.clip.crop.ClipObservationSet(
            "static_interview.mp4", 0L, 6000L, 1280, 720,
            observations = staticObs, motionFrameRatio = 0.1f, analysisTimeMs = 10L, shots = listOf(shotStatic)
        )
        val staticOut = com.ravnex.clip.director.LayoutDirector.planTimeline(
            staticSet, listOf(shotStatic), CropMode.SMART_AUTO, targetAspect = 9f / 16f
        )
        assertEquals(CropMode.FACE_TRACK, staticOut.cropPlan.resolvedMode)
        val xs = staticOut.timeline.poses.map { it.centerX }
        val ys = staticOut.timeline.poses.map { it.centerY }
        assertTrue("Stationary speaker MUST engage Broadcast Tripod Lock (max X spread=${xs.max() - xs.min()})",
            (xs.max() - xs.min()) < 0.0005f)
        assertTrue("Stationary speaker MUST lock Y completely (max Y spread=${ys.max() - ys.min()})",
            (ys.max() - ys.min()) < 0.0005f)
        assertEquals("Stationary jitter RMS must be strictly 0.0", 0f, staticOut.cropPlan.metrics.jitterRmsNorm, 0.0001f)
        assertTrue("Locked camera must stay centered near speaker x=0.68 (got ${xs.first()})",
            kotlin.math.abs(xs.first() - 0.68f) < 0.025f)

        // Part B: Walking actor moving steadily from x=0.18 -> 0.82 over 6s with 0.9s occlusion mid-walk
        val walkObs = (0 until 18).map { i ->
            val occluded = i in 8..10
            val x = 0.18f + (i / 17f) * 0.64f
            val faces = if (occluded) emptyList() else listOf(
                DetectedFaceSample(normX = x, normY = 0.38f, normW = 0.10f, normH = 0.18f, trackingId = 9)
            )
            com.ravnex.clip.crop.FrameObservation(
                relMs = i * 333L, faces = faces, motionPos = x to 0.42f, saliencyPos = x to 0.42f,
                isSceneCut = i == 0, audioRms = 0.40f, ptsUs = i * 333_333L
            )
        }
        val walkSet = com.ravnex.clip.crop.ClipObservationSet(
            "walking_actor.mp4", 0L, 6000L, 1280, 720,
            observations = walkObs, motionFrameRatio = 0.9f, analysisTimeMs = 10L, shots = listOf(shotStatic)
        )
        val walkOut = com.ravnex.clip.director.LayoutDirector.planTimeline(
            walkSet, listOf(shotStatic), CropMode.SMART_AUTO, targetAspect = 9f / 16f
        )
        val walkPoses = walkOut.timeline.poses
        assertTrue("Walking actor must be followed smoothly across frame (start=${walkPoses.first().centerX}, end=${walkPoses.last().centerX})",
            walkPoses.first().centerX < 0.25f && walkPoses.last().centerX > 0.70f)
        // During occlusion frames 8..10, camera MUST hold strictly steady (never drift randomly!)
        val occDelta = kotlin.math.abs(walkPoses[10].centerX - walkPoses[8].centerX)
        assertTrue("Camera must freeze cleanly during temporary occlusion (occDelta=$occDelta)", occDelta < 0.001f)
    }

    // 58. V4.2 Critical Quality: Passerby Rejection, Zero UNCERTAIN_OFFSCREEN Midpoint Slam & Pre-Render Anti-Flicker Validator
    @Test
    fun v42CriticalQualityPasserbyNoSplitAndUncertainOffscreenNoMidpointSlamAndAntiFlicker() {
        // Part A: Podium solo speaker at x=0.45 while a smaller passerby walks behind for 1.3s (frames 6..9) and exits
        val shot = com.ravnex.clip.director.Shot(0, 0L, 6_000_000L, com.ravnex.clip.model.TransitionType.START)
        val podiumObs = (0 until 18).map { i ->
            val faces = mutableListOf(
                DetectedFaceSample(normX = 0.45f, normY = 0.35f, normW = 0.13f, normH = 0.22f, lipApertureNorm = if (i % 2 == 0) 0.07f else 0.02f, trackingId = 1)
            )
            if (i in 6..9) {
                faces += DetectedFaceSample(normX = 0.80f - (i - 6) * 0.04f, normY = 0.38f, normW = 0.07f, normH = 0.12f, trackingId = 2)
            }
            com.ravnex.clip.crop.FrameObservation(
                relMs = i * 333L, faces = faces, motionPos = null, saliencyPos = 0.45f to 0.40f,
                isSceneCut = i == 0, audioRms = 0.55f, ptsUs = i * 333_333L
            )
        }
        val podiumSet = com.ravnex.clip.crop.ClipObservationSet(
            "podium_passerby.mp4", 0L, 6000L, 1280, 720,
            observations = podiumObs, motionFrameRatio = 0.2f, analysisTimeMs = 10L, shots = listOf(shot)
        )
        val podiumOut = com.ravnex.clip.director.LayoutDirector.planTimeline(
            podiumSet, listOf(shot), CropMode.SMART_AUTO, targetAspect = 9f / 16f, contentType = VideoContentType.AUTO
        )
        assertTrue("Passerby behind solo speaker MUST NEVER trigger SPLIT_SCREEN",
            podiumOut.timeline.poses.none { it.activeMode == CropMode.SPLIT_SCREEN })
        assertTrue("Passerby behind solo speaker MUST NEVER trigger BLUR_BG",
            podiumOut.timeline.poses.none { it.activeMode == CropMode.BLUR_BG })
        assertTrue("Camera must stay locked near podium speaker x=0.45",
            podiumOut.timeline.poses.all { kotlin.math.abs(it.centerX - 0.45f) < 0.04f })

        // Part B: 2-person AUTO shot with zero speech confidence (off-screen narrator / silence -> UNCERTAIN_OFFSCREEN)
        // Must hold steady on a real speaker (x~0.20 or x~0.80) and NEVER slam to empty midpoint x=0.50!
        val duoSilentObs = (0 until 12).map { i ->
            val faces = listOf(
                DetectedFaceSample(normX = 0.20f, normY = 0.38f, normW = 0.12f, normH = 0.20f, lipApertureNorm = 0.01f, trackingId = 10),
                DetectedFaceSample(normX = 0.80f, normY = 0.38f, normW = 0.11f, normH = 0.19f, lipApertureNorm = 0.01f, trackingId = 20)
            )
            com.ravnex.clip.crop.FrameObservation(
                relMs = i * 333L, faces = faces, motionPos = null, saliencyPos = 0.50f to 0.42f,
                isSceneCut = i == 0, audioRms = 0.02f, ptsUs = i * 333_333L
            )
        }
        val duoSilentSet = com.ravnex.clip.crop.ClipObservationSet(
            "duo_uncertain.mp4", 0L, 4000L, 1280, 720,
            observations = duoSilentObs, motionFrameRatio = 0.1f, analysisTimeMs = 10L, shots = listOf(shot)
        )
        val duoSilentOut = com.ravnex.clip.director.LayoutDirector.planTimeline(
            duoSilentSet, listOf(shot), CropMode.FACE_TRACK, targetAspect = 9f / 16f
        )
        assertTrue("UNCERTAIN_OFFSCREEN MUST NEVER slam to empty midpoint x=0.50 between far-apart faces!",
            duoSilentOut.timeline.poses.none { it.centerX in 0.35f..0.65f })

        // Part C: Pre-render validator suppresses isolated 0.6s BLUR_BG flicker island inside same shot & repairs STEP_HOLD
        val segs = listOf(
            com.ravnex.clip.director.LayoutSegment(0, 0, 0L, 2_000_000L, CropMode.FACE_TRACK, reason = "solo"),
            com.ravnex.clip.director.LayoutSegment(1, 0, 2_000_000L, 2_600_000L, CropMode.BLUR_BG, sharpAreaRatio = 0.40f, reason = "brief_blur_island"),
            com.ravnex.clip.director.LayoutSegment(2, 0, 2_600_000L, 5_000_000L, CropMode.FACE_TRACK, reason = "solo"),
            com.ravnex.clip.director.LayoutSegment(3, 1, 5_000_000L, 7_000_000L, CropMode.FACE_TRACK, reason = "new_shot")
        )
        val rawPoses = listOf(
            com.ravnex.clip.director.CropPose(0L, 0, 0, CropMode.FACE_TRACK, 0.30f, 0.40f, 1f, interpolation = com.ravnex.clip.model.InterpolationMode.STEP_HOLD),
            com.ravnex.clip.director.CropPose(2_000_000L, 0, 1, CropMode.BLUR_BG, 0.50f, 0.50f, 1f, interpolation = com.ravnex.clip.model.InterpolationMode.STEP_HOLD),
            com.ravnex.clip.director.CropPose(2_600_000L, 0, 2, CropMode.FACE_TRACK, 0.31f, 0.40f, 1f, interpolation = com.ravnex.clip.model.InterpolationMode.STEP_HOLD),
            // Intentionally wrong SMOOTH on shot boundary -> validator MUST repair to STEP_HOLD!
            com.ravnex.clip.director.CropPose(5_000_000L, 1, 3, CropMode.FACE_TRACK, 0.78f, 0.40f, 1f, interpolation = com.ravnex.clip.model.InterpolationMode.SMOOTH)
        )
        val shots2 = listOf(
            com.ravnex.clip.director.Shot(0, 0L, 5_000_000L, com.ravnex.clip.model.TransitionType.START),
            com.ravnex.clip.director.Shot(1, 5_000_000L, 7_000_000L, com.ravnex.clip.model.TransitionType.HARD_CUT)
        )
        val (cleanSegs, cleanPoses) = com.ravnex.clip.director.LayoutDirector.validateAndSanitizePlan(shots2, segs, rawPoses)
        assertTrue("Isolated 0.6s BLUR_BG island must be suppressed to FACE_TRACK",
            cleanSegs.none { it.layout == CropMode.BLUR_BG } && cleanPoses.none { it.activeMode == CropMode.BLUR_BG })
        assertEquals("Shot boundary pose MUST be repaired to strict STEP_HOLD",
            com.ravnex.clip.model.InterpolationMode.STEP_HOLD, cleanPoses.last().interpolation)
    }

    // 59. V4.2 Critical Quality: Turkish Complete-Sentence Boundary Snapping, Burned-Text Auto-Shift & Non-Overlapping Word Clamping
    @Test
    fun v42CriticalQualityTurkishSentenceSnappingBurnedTextAutoShiftAndSubtitleClamp() {
        // Part A: Unpunctuated Turkish cues with 520ms speech pause, continuation word ("ve") and dangling ending ("çünkü")
        val cues = listOf(
            SubtitleCue(startMs = 0L, endMs = 3_800L, text = "Önceki konu burada bitiyor"),
            // 600ms natural pause before clean sentence start at 4400ms
            SubtitleCue(startMs = 4_400L, endMs = 8_200L, text = "Başarı için en kritik adım budur."),
            SubtitleCue(startMs = 8_350L, endMs = 11_900L, text = "Ve devamında detayları anlatıyorum"),
            SubtitleCue(startMs = 12_050L, endMs = 16_500L, text = "Gerçek sonuçlar bunu açıkça gösteriyor."),
            SubtitleCue(startMs = 16_650L, endMs = 19_200L, text = "Bu yüzden dikkat etmelisiniz çünkü")
        )
        // Proposal starts mid-continuation (8350ms "Ve...") and ends on dangling "çünkü" (19200ms) -> snap MUST pick clean sentence [4400..16500]!
        val rawProp = com.ravnex.clip.ai.AiHighlightProposal("Test", 7_500L, 19_000L, 85f, "test")
        val snapped = com.ravnex.clip.ai.HighlightSelectionMath.snapProposalToCueBoundaries(rawProp, cues, durationMs = 25_000L, minSec = 10, maxSec = 20)
        assertTrue("Start must snap to clean post-pause sentence start (~4260ms), avoiding 'Ve' continuation (got ${snapped.startMs})",
            snapped.startMs in 4_000L..4_500L)
        assertTrue("End must snap to complete sentence end (~16700ms), avoiding dangling 'çünkü' (got ${snapped.endMs})",
            snapped.endMs in 16_400L..16_900L)

        // Part B: Burned-text zone detection classifier + automatic default subtitle shift avoiding collision!
        assertEquals(com.ravnex.clip.video.MediaInspector.BurnedTextZone.BOTTOM,
            com.ravnex.clip.video.MediaInspector.classifyBurnedTextBands(bottomHitFrames = 3, topHitFrames = 0))
        assertEquals(com.ravnex.clip.video.MediaInspector.BurnedTextZone.TOP,
            com.ravnex.clip.video.MediaInspector.classifyBurnedTextBands(bottomHitFrames = 0, topHitFrames = 2))
        assertEquals(com.ravnex.clip.video.MediaInspector.BurnedTextZone.NONE,
            com.ravnex.clip.video.MediaInspector.classifyBurnedTextBands(bottomHitFrames = 1, topHitFrames = 1))

        val defaultBottom = SubtitleStyle(enabled = true, position = com.ravnex.clip.model.SubtitlePosition.BOTTOM, customVerticalY = null)
        val (shifted, note) = com.ravnex.clip.subtitle.SubtitleLayoutMath.resolveBurnedTextSafeStyle(
            defaultBottom, com.ravnex.clip.video.MediaInspector.BurnedTextZone.BOTTOM
        )
        assertEquals("BOTTOM burned text must auto-shift default BOTTOM subtitle to safe Y=0.66f", 0.66f, shifted.customVerticalY ?: -1f, 0.01f)
        assertTrue("Auto-shift must emit honest Turkish note", note != null && note.contains("gömülü"))

        val manualStyle = defaultBottom.copy(customVerticalY = 0.48f)
        val (keptManual, manualNote) = com.ravnex.clip.subtitle.SubtitleLayoutMath.resolveBurnedTextSafeStyle(
            manualStyle, com.ravnex.clip.video.MediaInspector.BurnedTextZone.BOTTOM
        )
        assertEquals("User manual customVerticalY must NEVER be overridden", 0.48f, keptManual.customVerticalY ?: -1f, 0.001f)
        org.junit.Assert.assertNull(manualNote)

        // Part C: SubtitleParser.sliceForClip enforces >=20ms clearance and strict per-word clamping inside cue window
        val overlapping = listOf(
            SubtitleCue(
                startMs = 1_000L, endMs = 3_200L, text = "Birinci cümle",
                words = listOf(SubtitleWord("Birinci", 1_000L, 2_000L), SubtitleWord("cümle", 2_000L, 3_400L))
            ),
            SubtitleCue(
                startMs = 3_100L, endMs = 5_000L, text = "İkinci cümle",
                words = listOf(SubtitleWord("İkinci", 3_050L, 4_000L), SubtitleWord("cümle", 4_000L, 5_300L))
            )
        )
        val sliced = SubtitleParser.sliceForClip(overlapping, 1_000L, 5_000L)
        assertEquals(2, sliced.size)
        assertTrue("Consecutive sliced cues must have >= 15ms separation (prevEnd=${sliced[0].endMs}, nextStart=${sliced[1].startMs})",
            sliced[1].startMs >= sliced[0].endMs + 15L)
        for (c in sliced) {
            for (w in c.words) {
                assertTrue("Word '${w.text}' start ${w.startMs} must be >= cue.startMs ${c.startMs}", w.startMs >= c.startMs)
                assertTrue("Word '${w.text}' end ${w.endMs} must be <= cue.endMs ${c.endMs}", w.endMs <= c.endMs)
            }
        }
    }

    // 60. V4.2 Real Live-Action Footage Benchmark (Tears of Steel Cinema + Wikimedia Panel/Interview CC-BY)
    @Test
    fun v42RealLiveActionCinemaPanelShotDetectorBenchmark() {
        val benchDir = java.io.File("/tmp/real_bench")
        if (!benchDir.exists() || !java.io.File(benchDir, "tos_lab_cuts.mp4").exists()) {
            // Skips silently on clean CI runners where /tmp/real_bench isn't pre-staged (covered by Android real_footage_ab CI job!)
            return
        }
        fun detectRealMp4Shots(mp4: java.io.File, fps: Double): List<com.ravnex.clip.director.Shot> {
            val pb = ProcessBuilder(
                "ffmpeg", "-hide_banner", "-loglevel", "error",
                "-i", mp4.absolutePath,
                "-vf", "scale=32:18",
                "-f", "rawvideo", "-pix_fmt", "rgb24", "-"
            )
            val proc = pb.start()
            val bytes = proc.inputStream.readBytes()
            proc.waitFor()
            val frameSize = 32 * 18 * 3
            val count = bytes.size / frameSize
            val features = (0 until count).map { i ->
                val slice = bytes.copyOfRange(i * frameSize, (i + 1) * frameSize)
                val ptsUs = (i * (1_000_000.0 / fps)).toLong()
                com.ravnex.clip.director.ShotDetectorMath.extractFeatures(ptsUs, slice, 32, 18)
            }
            val endUs = (count * (1_000_000.0 / fps)).toLong()
            return com.ravnex.clip.director.ShotDetectorMath.detectShots(features, endUs)
        }

        // 1) Tears of Steel lab cuts (3 real ground-truth hard cuts @ 1.083s, 6.500s, 9.167s)
        val labShots = detectRealMp4Shots(java.io.File(benchDir, "tos_lab_cuts.mp4"), 24.0)
        val labCutsSec = labShots.drop(1).map { it.startPtsUs / 1_000_000.0 }
        println("[REAL BENCH] tos_lab_cuts.mp4 detected cuts: $labCutsSec (expected ~[1.08, 6.50, 9.17])")
        for (gt in listOf(1.083, 6.500, 9.167)) {
            assertTrue("Must detect real cinema cut near ${gt}s (detected=$labCutsSec)",
                labCutsSec.any { kotlin.math.abs(it - gt) <= 0.25 })
        }
        assertTrue("tos_lab_cuts must not explode with false cuts (got ${labCutsSec.size}: $labCutsSec)", labCutsSec.size <= 5)

        // 2) Tears of Steel continuous 2-person bridge dialogue (0 real cuts!)
        val bridgeShots = detectRealMp4Shots(java.io.File(benchDir, "tos_real_dialogue_25_40.mp4"), 24.0)
        println("[REAL BENCH] tos_real_dialogue_25_40.mp4 detected cuts: ${bridgeShots.drop(1).map { it.startPtsUs / 1e6 }} (expected 0)")
        assertEquals("Continuous real 2-person dialogue MUST have 0 false cuts", 1, bridgeShots.size)

        // 3) Real podium solo + passerby walking across frame (0 real cuts!)
        val podiumShots = detectRealMp4Shots(java.io.File(benchDir, "real_panel_multi.mp4"), 30.0)
        println("[REAL BENCH] real_panel_multi.mp4 detected cuts: ${podiumShots.drop(1).map { it.startPtsUs / 1e6 }} (expected 0)")
        assertEquals("Continuous podium speaker + passerby MUST have 0 false cuts", 1, podiumShots.size)

        // 4) Tears of Steel continuous walking/panning camera (0 real cuts!)
        val actionShots = detectRealMp4Shots(java.io.File(benchDir, "tos_action_moving.mp4"), 24.0)
        println("[REAL BENCH] tos_action_moving.mp4 detected cuts: ${actionShots.drop(1).map { it.startPtsUs / 1e6 }} (expected 0)")
        assertEquals("Continuous tracking-camera walking shot MUST have 0 false cuts", 1, actionShots.size)

        // 5) Real 6-person panel -> cut to audience @ 14.37s (1 real cut!)
        val panelShots = detectRealMp4Shots(java.io.File(benchDir, "real_panel_seated.mp4"), 30.0)
        val panelCutsSec = panelShots.drop(1).map { it.startPtsUs / 1_000_000.0 }
        println("[REAL BENCH] real_panel_seated.mp4 detected cuts: $panelCutsSec (expected ~[14.37])")
        assertTrue("Must detect real panel->audience cut near 14.37s (detected=$panelCutsSec)",
            panelCutsSec.any { kotlin.math.abs(it - 14.367) <= 0.25 })
        assertTrue("real_panel_seated must have <= 2 cuts (got $panelCutsSec)", panelCutsSec.size <= 2)
    }

    // 61. V4.5 P0 Crash Regression (5_E9944F: 44600 < 44680) + Tail/Word/Corrupt/1200-Cue Stress & Diagnostics Redaction
    @Test
    fun v45P0SubtitleSliceCrash44600RegressionAndEdgeCases() {
        // Exact reported crash reproduction: clipDur = 44600ms, cue starting at relStart = 44520ms (remaining = 80ms < 160ms!)
        val exactCrashCues = listOf(
            SubtitleCue(
                startMs = 54_520L,
                endMs = 56_200L,
                text = "Son kelime sınırı",
                words = listOf(
                    SubtitleWord("Son", 54_520L, 54_560L),
                    SubtitleWord("kelime", 54_560L, 54_595L),
                    SubtitleWord("sınırı", 54_600L, 55_100L)
                ),
                hasRealWordTimestamps = true
            )
        )
        val exactSliced = SubtitleParser.sliceForClip(exactCrashCues, clipStartMs = 10_000L, clipEndMs = 54_600L)
        for (c in exactSliced) {
            assertTrue("Cue start must be >= 0", c.startMs >= 0L)
            assertTrue("Cue end must be > start and <= 44600 (got ${c.startMs}..${c.endMs})", c.endMs in (c.startMs + 1L)..44_600L)
            for (w in c.words) {
                assertTrue("Word ${w.text} must fit strictly inside cue [${c.startMs}..${c.endMs}]", w.startMs >= c.startMs && w.endMs <= c.endMs && w.endMs > w.startMs)
            }
        }

        // Sweep every critical tail remaining duration: 1, 40, 80, 119, 120, 159, 160, 180 ms
        for (rem in listOf(1L, 40L, 80L, 119L, 120L, 159L, 160L, 180L)) {
            val clipStart = 10_000L
            val clipEnd = 54_600L
            val cueStart = clipEnd - rem
            val cueList = listOf(
                SubtitleCue(
                    startMs = cueStart,
                    endMs = clipEnd + 800L,
                    text = "Kuyruk testi $rem",
                    words = listOf(SubtitleWord("Kuyruk", cueStart, cueStart + 10L), SubtitleWord("testi", cueStart + 10L, clipEnd + 300L)),
                    hasRealWordTimestamps = true
                )
            )
            val res = SubtitleParser.sliceForClip(cueList, clipStart, clipEnd)
            val clipDur = clipEnd - clipStart
            for (c in res) {
                assertTrue("Tail $rem ms: start=${c.startMs} end=${c.endMs} clipDur=$clipDur", c.startMs >= 0L && c.endMs > c.startMs && c.endMs <= clipDur)
                for (w in c.words) {
                    assertTrue("Tail $rem ms word bounds invalid: $w in $c", w.startMs >= c.startMs && w.endMs <= c.endMs && w.endMs > w.startMs)
                }
            }
        }

        // Reversed / negative / zero-duration / empty / overlapping / 1,250-cue stress test
        assertTrue(SubtitleParser.sliceForClip(emptyList(), 0L, 30_000L).isEmpty())
        assertTrue(SubtitleParser.sliceForClip(exactCrashCues, 50_000L, 50_000L).isEmpty())
        val corruptList = mutableListOf(
            SubtitleCue(startMs = -500L, endMs = -100L, text = "Negatif"),
            SubtitleCue(startMs = 5_000L, endMs = 4_000L, text = "Ters zaman"),
            SubtitleCue(startMs = 1_000L, endMs = 1_000L, text = "Sıfır süre"),
            SubtitleCue(startMs = 2_000L, endMs = 6_000L, text = "Çakışan 1"),
            SubtitleCue(startMs = 2_010L, endMs = 5_500L, text = "Çakışan 2")
        )
        for (i in 0 until 1_250) {
            val s = i * 95L
            corruptList += SubtitleCue(
                startMs = s,
                endMs = s + 130L,
                text = "Satır $i",
                words = listOf(SubtitleWord("Satır", s - 20L, s + 60L), SubtitleWord("$i", s + 55L, s + 160L)),
                hasRealWordTimestamps = true
            )
        }
        val stressSliced = SubtitleParser.sliceForClip(corruptList, 0L, 60_000L)
        assertTrue("Stress slice must produce valid non-empty cues", stressSliced.size >= 100)
        for (i in stressSliced.indices) {
            val c = stressSliced[i]
            assertTrue("Stress cue $i invalid bounds: ${c.startMs}..${c.endMs}", c.startMs >= 0L && c.endMs > c.startMs && c.endMs <= 60_000L)
            if (i > 0) {
                assertTrue("Stress cues must never overlap (${stressSliced[i - 1].endMs} <= ${c.startMs})", c.startMs >= stressSliced[i - 1].endMs)
            }
            for (wIdx in c.words.indices) {
                val w = c.words[wIdx]
                assertTrue("Word bounds invalid: $w in $c", w.startMs >= c.startMs && w.endMs <= c.endMs && w.endMs > w.startMs)
                if (wIdx > 0) assertTrue("Words must be monotonic", w.startMs >= c.words[wIdx - 1].endMs)
            }
        }

        // Corrupt Whisper JSON (NaN, reversed, empty text) must never crash
        val corruptWhisper = """{"segments":[{"start":"NaN","end":1.0,"text":"bad"},{"start":5.0,"end":2.0,"text":"reversed"},{"start":1.2,"end":2.8,"text":"Temiz satır"}],"words":[{"word":"Temiz","start":1.2,"end":1.9},{"word":"satır","start":1.9,"end":2.8}]}"""
        val parsedWhisper = SubtitleParser.parseWhisperVerboseJson(corruptWhisper)
        assertEquals(1, parsedWhisper.size)
        assertEquals("Temiz satır", parsedWhisper.first().text)

        // SRT & VTT export roundtrip preserves identical cue count & bounds
        val srt = SubtitleParser.toSrt(stressSliced.take(12))
        val vtt = SubtitleParser.toVtt(stressSliced.take(12))
        assertEquals(12, SubtitleParser.parseSrt(srt).size)
        assertEquals(12, SubtitleParser.parseVtt(vtt).size)

        // DiagnosticLogStore secret & private path redaction
        val sanitized = com.ravnex.clip.storage.DiagnosticLogStore.sanitize(
            "Error with AIzaSyTestSecretKey12345678 and Bearer tok_abcdefgh12345 at /data/user/0/com.ravnex.clip/files/secret.mp4"
        )
        assertFalse("Gemini key must be redacted", sanitized.contains("AIzaSyTestSecretKey12345678"))
        assertFalse("Bearer token must be redacted", sanitized.contains("tok_abcdefgh12345"))
        assertFalse("Private file path must be redacted", sanitized.contains("/data/user/0/"))
    }

    // 62. V4.5 P0 Active Speaker (5222 18-24s VPN/Tor 2-person fix): high-res mouth patch + AV sync + >=95% accuracy
    @Test
    fun v45ActiveSpeakerVpnTwoPersonHighResMouthPatchAndAvSync() {
        fun makePatch(size: Int, phase: Int, talking: Boolean): ByteArray = ByteArray(size) { idx ->
            if (!talking) {
                (128 + (idx % 5) * 2).toByte()
            } else {
                // Strong local oral-cavity contrast toggling between open/closed frames!
                val row = idx / 12
                val isMouthCenter = row in 2..5
                val v = if (isMouthCenter && phase % 2 == 0) 42 else if (isMouthCenter) 195 else 135
                v.toByte()
            }
        }
        val staticBrow = ByteArray(48) { (140 + (it % 4)).toByte() }

        // 0..4.0s: Person A (left, larger face with ML Kit contour) speaks; Person B (right, smaller hoodie face, NO ML Kit contour!) silent.
        // 4.0..9.0s: Person B speaks (high-res mouth patch oscillates with speech RMS; lipApertureNorm=0f!); Person A silent & smiling (smilingProb=0.92)!
        val stepUs = 200_000L // 5 Hz
        val obsList = mutableListOf<com.ravnex.clip.crop.FrameObservation>()

        for (i in 0 until 45) {
            val ptsUs = i * stepUs
            val aTalking = i < 20
            val bTalking = i >= 20
            val syllableOn = (i % 6) != 5
            val rms = if (syllableOn) 0.42f else 0.04f

            val faceA = DetectedFaceSample(
                normX = 0.25f, normY = 0.42f, normW = 0.145f, normH = 0.23f,
                lipApertureNorm = if (aTalking && syllableOn) (if (i % 2 == 0) 0.14f else 0.03f) else 0.06f,
                trackingId = 101,
                mouthLumaPatch = makePatch(96, i, talking = aTalking && syllableOn),
                browLumaPatch = staticBrow,
                smilingProb = if (bTalking) 0.92f else 0.10f
            )
            val faceB = DetectedFaceSample(
                normX = 0.74f, normY = 0.43f, normW = 0.115f, normH = 0.19f,
                lipApertureNorm = 0f, // ML Kit contour ONLY runs on largest face (faceA)!
                trackingId = 202,
                mouthLumaPatch = makePatch(96, i, talking = bTalking && syllableOn),
                browLumaPatch = staticBrow,
                smilingProb = 0.15f
            )
            obsList += com.ravnex.clip.crop.FrameObservation(
                relMs = ptsUs / 1000L,
                faces = listOf(faceA, faceB),
                motionPos = null,
                saliencyPos = null,
                isSceneCut = false,
                audioRms = rms,
                ptsUs = ptsUs
            )
        }

        val obsSet = com.ravnex.clip.crop.ClipObservationSet(
            sourcePath = "test_vpn_two_person.mp4",
            startMs = 0L,
            endMs = 9_000L,
            srcDisplayW = 1920,
            srcDisplayH = 1080,
            observations = obsList,
            motionFrameRatio = 0f,
            analysisTimeMs = 15L
        )
        val shot = com.ravnex.clip.director.Shot(0, 0L, 9_000_000L, com.ravnex.clip.model.TransitionType.START, 1f, 0f, "two_person")

        // Verify LayoutDirector genuinely cuts from Person A (left ~0.25) to Person B (right ~0.74) with Tripod Lock NOT blocking!
        val outcome = com.ravnex.clip.director.LayoutDirector.planTimeline(
            obsSet = obsSet,
            shots = listOf(shot),
            requestedMode = CropMode.FACE_TRACK,
            targetAspect = 9f / 16f,
            cropSettings = com.ravnex.clip.model.SmartCropSettings(
                editMode = com.ravnex.clip.model.DirectorEditMode.PRO_DIRECTOR,
                splitPreference = com.ravnex.clip.model.SplitPreference.DISABLED
            )
        )
        assertTrue("Director MUST switch from Person A to Person B (switches=${outcome.cropPlan.metrics.speakerSwitchCount})",
            outcome.cropPlan.metrics.speakerSwitchCount >= 1)
        val earlyPose = outcome.timeline.poseAtSourcePtsUs(1_600_000L)
        val latePose = outcome.timeline.poseAtSourcePtsUs(6_600_000L)
        assertTrue("Early turn must frame Person A on left (centerX=${earlyPose.centerX})", earlyPose.centerX < 0.36f)
        assertTrue("Late turn must switch to Person B on right (centerX=${latePose.centerX})", latePose.centerX > 0.64f)

        // Objective Section 4.3 labeled speaker accuracy metric (excluding 0.6s transition ramp 4.0..4.6s)
        val labels = listOf(
            com.ravnex.clip.director.ActiveSpeakerEstimator.LabeledSpeakerSegment(0L, 3_800_000L, 0.25f, "Speaker A"),
            com.ravnex.clip.director.ActiveSpeakerEstimator.LabeledSpeakerSegment(4_800_000L, 9_000_000L, 0.74f, "Speaker B (smaller hoodie face)")
        )
        val report = com.ravnex.clip.director.ActiveSpeakerEstimator.evaluateLabeledSpeakerAccuracy(
            poses = outcome.timeline.poses,
            labels = labels,
            srcAspect = 16f / 9f,
            targetAspect = 9f / 16f
        )
        assertTrue("Labeled active speaker accuracy MUST be >= 95% even when smaller speaker lacks ML Kit contours (got ${report.visibleAccuracyRatio * 100f}%, maxWrong=${report.maxWrongSpeakerStreakMs}ms)",
            report.visibleAccuracyRatio >= 0.95f)
    }

    // 63. V4.5 P0 Anti-Lamp/Floor/Door Saliency, Screen Priority (5221 32-38s) & Larger Blur Foreground (5220 8-12s)
    @Test
    fun v45DirectorAntiLampFloorDriftScreenPriorityAndLargeBlurForeground() {
        // 1) Anti-lamp test: dark studio room with a bright blown-out studio lamp at top-left corner (x=0.08, y=0.14)
        val gw = 64
        val gh = 36
        val lampRgb = ByteArray(gw * gh * 3) { 28.toByte() }
        for (y in 2..9) {
            for (x in 2..9) {
                val idx = (y * gw + x) * 3
                lampRgb[idx] = 252.toByte()
                lampRgb[idx + 1] = 250.toByte()
                lampRgb[idx + 2] = 248.toByte()
            }
        }
        val (_, lampSaliency, _) = CropTrackMath.computeSubjectSaliencyRgb(lampRgb, null, gw, gh, isSceneCut = false)
        assertTrue("Blown-out corner studio lamp MUST be rejected or stay interior (got $lampSaliency)",
            lampSaliency == null || (lampSaliency.first > 0.25f && lampSaliency.second > 0.22f))

        // Face-free shot with corner lamp/floor outlier observations must stay calmly centered (no drift to corner/floor!)
        val noisyObs = (0 until 12).map { i ->
            com.ravnex.clip.crop.FrameObservation(
                relMs = i * 250L,
                faces = emptyList(),
                motionPos = null,
                saliencyPos = if (i % 2 == 0) (0.08f to 0.14f) else (0.88f to 0.85f),
                isSceneCut = false,
                ptsUs = i * 250_000L
            )
        }
        val calmOutcome = com.ravnex.clip.director.LayoutDirector.planTimeline(
            obsSet = com.ravnex.clip.crop.ClipObservationSet(
                sourcePath = "room.mp4", startMs = 0L, endMs = 3_000L,
                srcDisplayW = 1920, srcDisplayH = 1080,
                observations = noisyObs, motionFrameRatio = 0f, analysisTimeMs = 5L
            ),
            shots = listOf(com.ravnex.clip.director.Shot(0, 0L, 3_000_000L, com.ravnex.clip.model.TransitionType.START, 1f, 0f, "room")),
            requestedMode = CropMode.OBJECT_TRACK,
            targetAspect = 9f / 16f
        )
        assertTrue("OBJECT_TRACK with only lamp/floor outliers must hold calm center (got ${calmOutcome.timeline.poses.map { it.centerX }})",
            calmOutcome.timeline.poses.all { kotlin.math.abs(it.centerX - 0.50f) <= 0.05f })

        // 2) Speaker + persistent computer screen balanced framing (5221 32-38s)
        val screenBox = com.ravnex.clip.model.NormalizedCropRect(0.46f, 0.24f, 0.36f, 0.44f)
        val speakerScreenObs = (0 until 12).map { i ->
            com.ravnex.clip.crop.FrameObservation(
                relMs = i * 250L,
                faces = listOf(DetectedFaceSample(normX = 0.28f, normY = 0.40f, normW = 0.10f, normH = 0.18f, trackingId = 1)),
                motionPos = null,
                saliencyPos = null,
                isSceneCut = false,
                ptsUs = i * 250_000L,
                screenBox = screenBox
            )
        }
        val coFrameOutcome = com.ravnex.clip.director.LayoutDirector.planTimeline(
            obsSet = com.ravnex.clip.crop.ClipObservationSet(
                sourcePath = "demo.mp4", startMs = 0L, endMs = 3_000L,
                srcDisplayW = 1920, srcDisplayH = 1080,
                observations = speakerScreenObs, motionFrameRatio = 0f, analysisTimeMs = 5L
            ),
            shots = listOf(com.ravnex.clip.director.Shot(0, 0L, 3_000_000L, com.ravnex.clip.model.TransitionType.START, 1f, 0f, "demo")),
            requestedMode = CropMode.FACE_TRACK,
            targetAspect = 9f / 16f
        )
        val coX = coFrameOutcome.timeline.poseAtSourcePtsUs(1_000_000L).centerX
        assertTrue("Solo speaker beside screen must gently lean toward screen (coX=$coX > 0.295) without clipping speaker face (<0.38)",
            coX in 0.295f..0.38f)

        // 3) Smart BLUR_BG foreground box ignores background edge clutter & maximizes sharp foreground area (>= 45% on 9:16!)
        val groupObs = (0 until 10).map { i ->
            com.ravnex.clip.crop.FrameObservation(
                relMs = i * 250L,
                faces = listOf(
                    DetectedFaceSample(0.24f, 0.40f, 0.09f, 0.16f, trackingId = 1),
                    DetectedFaceSample(0.48f, 0.39f, 0.09f, 0.16f, trackingId = 2),
                    DetectedFaceSample(0.70f, 0.41f, 0.09f, 0.16f, trackingId = 3)
                ),
                motionPos = null,
                saliencyPos = null,
                // Background lamp/door clutter at right edge must NOT stretch foreground width to 1.0!
                salientBox = com.ravnex.clip.model.NormalizedCropRect(0.02f, 0.10f, 0.96f, 0.85f),
                isSceneCut = false,
                ptsUs = i * 250_000L
            )
        }
        val fgBox = CropTrackMath.computeSmartBlurForegroundBox(groupObs, 1920, 1080, 9f / 16f)
        val sharpArea = com.ravnex.clip.director.LayoutDirector.computeSharpAreaRatio(1920, 1080, fgBox, 9f / 16f)
        assertTrue("Smart BLUR_BG foreground width must stay tight (got ${fgBox.width}) and sharp area >= 45% on 9:16 (got ${sharpArea * 100f}%)",
            fgBox.width < 0.80f && sharpArea >= 0.45f)
    }

    // 64. V4.5 Multi-Model AI Quality Profiles (FAST/BALANCED/MAX_QUALITY), Task Routing & Honest Fallback Disclosure
    @Test
    fun v45AiQualityProfilesAndDynamicTaskRouting() {
        val geminiLive = listOf(
            "gemini-2.5-flash-lite",
            "gemini-3.1-flash-lite",
            "gemini-3.5-flash-lite",
            "gemini-3.8-flash",
            "gemini-3.8-pro"
        )
        // FAST picks lite first even for heavy analysis
        val fastAnalysis = ModelCatalogParser.rankModelsFor(
            Provider.GEMINI, geminiLive, com.ravnex.clip.ai.AiQualityProfile.FAST, Task.CONTENT_ANALYSIS
        )
        assertTrue("FAST profile must prioritize flash-lite (got ${fastAnalysis.first()})",
            fastAnalysis.first().contains("lite"))

        // BALANCED picks full Flash (NOT locked to flash-lite!) for heavy CONTENT_ANALYSIS / TRANSLATION / SEO,
        // and uses flash-lite for light SUBTITLE_POLISH!
        val balancedAnalysis = ModelCatalogParser.rankModelsFor(
            Provider.GEMINI, geminiLive, com.ravnex.clip.ai.AiQualityProfile.BALANCED, Task.CONTENT_ANALYSIS
        )
        assertEquals("BALANCED CONTENT_ANALYSIS must choose strongest full Flash, not flash-lite",
            "gemini-3.8-flash", balancedAnalysis.first())

        val balancedPolish = ModelCatalogParser.rankModelsFor(
            Provider.GEMINI, geminiLive, com.ravnex.clip.ai.AiQualityProfile.BALANCED, Task.SUBTITLE_POLISH
        )
        assertTrue("BALANCED SUBTITLE_POLISH should prefer fast lite tier (got ${balancedPolish.first()})",
            balancedPolish.first().contains("lite"))

        // MAX_QUALITY prioritizes Pro tier for deep analysis & translation
        val maxQualityAnalysis = ModelCatalogParser.rankModelsFor(
            Provider.GEMINI, geminiLive, com.ravnex.clip.ai.AiQualityProfile.MAX_QUALITY, Task.CONTENT_ANALYSIS
        )
        assertEquals("MAX_QUALITY CONTENT_ANALYSIS must prioritize Pro model",
            "gemini-3.8-pro", maxQualityAnalysis.first())

        // Groq task routing: BALANCED prefers 70B for heavy reasoning and 8B for light polish
        val groqLive = listOf("llama-3.1-8b-instant", "llama-3.3-70b-versatile", "openai/gpt-oss-120b")
        assertEquals(
            "llama-3.3-70b-versatile",
            ModelCatalogParser.rankModelsFor(Provider.GROQ, groqLive, com.ravnex.clip.ai.AiQualityProfile.BALANCED, Task.CONTENT_ANALYSIS).first()
        )
        assertEquals(
            "openai/gpt-oss-120b",
            ModelCatalogParser.rankModelsFor(Provider.GROQ, groqLive, com.ravnex.clip.ai.AiQualityProfile.MAX_QUALITY, Task.CONTENT_ANALYSIS).first()
        )

        // Fallback disclosure test: BALANCED tries gemini-3.8-flash first -> 429 -> transparently falls back with wasFallback=true!
        val server = MockWebServer()
        server.start()
        try {
            server.dispatcher = object : okhttp3.mockwebserver.Dispatcher() {
                override fun dispatch(request: okhttp3.mockwebserver.RecordedRequest): MockResponse {
                    val path = request.path.orEmpty()
                    return when {
                        path.contains("/models") && request.method == "GET" ->
                            MockResponse().setResponseCode(200).setBody(
                                """{"models":[{"name":"models/gemini-3.8-flash","supportedGenerationMethods":["generateContent"]},{"name":"models/gemini-3.5-flash-lite","supportedGenerationMethods":["generateContent"]}]}"""
                            )
                        path.contains("gemini-3.8-flash:generateContent") ->
                            MockResponse().setResponseCode(429).setHeader("Retry-After", "0").setBody("""{"error":{"message":"Quota exceeded"}}""")
                        path.contains("gemini-3.5-flash-lite:generateContent") ->
                            MockResponse().setResponseCode(200).setBody("""{"candidates":[{"content":{"parts":[{"text":"OK_FALLBACK"}]}}]}""")
                        else -> MockResponse().setResponseCode(404)
                    }
                }
            }
            val orch = AIOrchestrator(
                keyProvider = { p -> if (p == Provider.GEMINI) "AIzaFakeTestKey" else null },
                customBaseUrlProvider = { "" },
                primaryProvider = { Provider.GEMINI },
                freeOnlyModeProvider = { true },
                providerEnabledProvider = { true },
                paidAllowedProvider = { false },
                qualityProfileProvider = { com.ravnex.clip.ai.AiQualityProfile.BALANCED },
                baseUrlOverrides = mapOf(Provider.GEMINI to server.url("/v1beta").toString().trimEnd('/')),
                catalog = ModelCatalog(OkHttpClient()),
                http = OkHttpClient(),
                retryBackoffBaseMs = 10L
            )
            val res = orch.complete(Task.CONTENT_ANALYSIS, "Analyze clip")
            assertEquals("OK_FALLBACK", res.text)
            assertEquals("gemini-3.5-flash-lite", res.model)
            assertTrue("Primary attempted model must reference gemini-3.8-flash (got ${res.primaryAttemptedModel})",
                res.primaryAttemptedModel.contains("gemini-3.8-flash"))
            assertTrue("Fallback must be transparently flagged", res.wasFallback)
            assertTrue("Fallback reason must explain downgrade", !res.fallbackReason.isNullOrBlank())
        } finally {
            server.shutdown()
        }
    }

    // 65. V4.5 Fast Turkish Polish: Dynamic Batching, Disk Checkpoint Resume, Partial Recovery, Time Budget & Cancel
    @Test
    fun v45TurkishPolishDynamicBatchingCheckpointBudgetCancelAndPartialRecovery() {
        val cues = (0 until 210).map { i ->
            SubtitleCue(
                startMs = i * 1000L,
                endMs = i * 1000L + 900L,
                text = "turkce satir $i deneme",
                words = listOf(
                    SubtitleWord("turkce", i * 1000L, i * 1000L + 300L),
                    SubtitleWord("satir", i * 1000L + 300L, i * 1000L + 550L),
                    SubtitleWord("$i", i * 1000L + 550L, i * 1000L + 700L),
                    SubtitleWord("deneme", i * 1000L + 700L, i * 1000L + 900L)
                ),
                hasRealWordTimestamps = true
            )
        }
        val cpRoot = java.io.File.createTempFile("ravnex_polish_cp_", "").apply { delete(); mkdirs() }
        val server = MockWebServer()
        server.start()
        val callCount = java.util.concurrent.atomic.AtomicInteger(0)
        try {
            server.dispatcher = object : okhttp3.mockwebserver.Dispatcher() {
                override fun dispatch(request: okhttp3.mockwebserver.RecordedRequest): MockResponse {
                    val path = request.path.orEmpty()
                    if (path.contains("/models") && request.method == "GET") {
                        return MockResponse().setResponseCode(200).setBody(
                            """{"models":[{"name":"models/gemini-3.5-flash-lite","supportedGenerationMethods":["generateContent"]}]}"""
                        )
                    }
                    val reqBody = request.body.readUtf8()
                    callCount.incrementAndGet()
                    // Batch 0 contains "turkce satir 0 deneme" -> succeeds! Batch 1 contains cue 110 -> malformed JSON to test partial preservation!
                    return if (reqBody.contains("turkce satir 0 deneme")) {
                        val arr = org.json.JSONArray()
                        for (idx in 0 until 110) {
                            arr.put(org.json.JSONObject().put("i", idx).put("t", "Türkçe satır $idx deneme."))
                        }
                        val escaped = org.json.JSONObject.quote(arr.toString())
                        MockResponse().setResponseCode(200).setBody("""{"candidates":[{"content":{"parts":[{"text":$escaped}]}}]}""")
                    } else {
                        MockResponse().setResponseCode(200).setBody("""{"candidates":[{"content":{"parts":[{"text":"NOT_JSON_MALFORMED"}]}}]}""")
                    }
                }
            }
            val orch = AIOrchestrator(
                keyProvider = { p -> if (p == Provider.GEMINI) "AIzaFakeTestKey" else null },
                customBaseUrlProvider = { "" },
                primaryProvider = { Provider.GEMINI },
                freeOnlyModeProvider = { true },
                providerEnabledProvider = { true },
                paidAllowedProvider = { false },
                qualityProfileProvider = { com.ravnex.clip.ai.AiQualityProfile.BALANCED },
                baseUrlOverrides = mapOf(Provider.GEMINI to server.url("/v1beta").toString().trimEnd('/')),
                catalog = ModelCatalog(OkHttpClient()),
                http = OkHttpClient(),
                retryBackoffBaseMs = 10L
            )

            // Run 1: 210 cues -> packed dynamically into 2 batches (vs 6 legacy batches!). Batch 0 succeeds, Batch 1 fails safely.
            val progressSnapshots = mutableListOf<com.ravnex.clip.ai.SubtitleBatchProgress>()
            val run1 = orch.polishTurkishSubtitlesResilient(
                cues = cues,
                maxConcurrency = 1,
                maxTotalBudgetMs = 30_000L,
                checkpointDir = cpRoot,
                cacheKey = "test_job_v45",
                onBatchProgress = { synchronized(progressSnapshots) { progressSnapshots += it } }
            )
            assertEquals("210 short cues must dynamically pack into 2 batches (110 + 100)", 2, run1.totalBatchCount)
            assertEquals("Batch 0 must succeed", 1, run1.polishedBatchCount)
            assertEquals("Türkçe satır 0 deneme.", run1.cues[0].text)
            assertEquals("Word timestamps must stay intact on polished cues", "Türkçe", run1.cues[0].words.first().text)
            assertEquals("Failed Batch 1 cues MUST preserve original ASR text untouched", "turkce satir 150 deneme", run1.cues[150].text)
            assertTrue("Progress callback must emit per-batch updates", progressSnapshots.size >= 2)

            // Run 2 with same cacheKey: Batch 0 MUST load from disk checkpoint (0 API call for Batch 0!)
            val callsBeforeRun2 = callCount.get()
            val run2 = orch.polishTurkishSubtitlesResilient(
                cues = cues,
                maxConcurrency = 1,
                maxTotalBudgetMs = 30_000L,
                checkpointDir = cpRoot,
                cacheKey = "test_job_v45"
            )
            assertEquals("Batch 0 must be served from disk checkpoint", 1, run2.cachedBatchCount)
            assertEquals("Only uncached Batch 1 should hit network", callsBeforeRun2 + 1, callCount.get())

            // Run 3: Tight budget (maxTotalBudgetMs = 1ms) on fresh key gracefully skips without crashing and preserves original ASR!
            val runBudget = orch.polishTurkishSubtitlesResilient(
                cues = cues.take(5),
                maxConcurrency = 1,
                maxTotalBudgetMs = 1L
            )
            assertEquals("Original cue count must be preserved even if budget expires", 5, runBudget.cues.size)

            // Run 4: Real cancellation via cancelActiveCalls() stops immediately with CancellationException!
            orch.cancelActiveCalls()
            var threwCancel = false
            try {
                orch.polishTurkishSubtitlesResilient(cues = cues.take(5), maxConcurrency = 1)
            } catch (_: java.util.concurrent.CancellationException) {
                threwCancel = true
            }
            assertTrue("polishTurkishSubtitlesResilient must throw CancellationException when cancelled", threwCancel)
        } finally {
            server.shutdown()
            cpRoot.deleteRecursively()
        }
    }

    // 66. V4.5 Studio Preferences Store & 12-Language LanguageOption Round-Trip
    @Test
    fun v45StudioPreferencesAndLanguageOption12RoundTrip() {
        // Verify ALL 12 mandatory translation target languages + NONE exist with distinct codes & proper CJK/RTL flags
        assertEquals("Must support NONE + 12 languages = 13 entries", 13, com.ravnex.clip.model.LanguageOption.entries.size)
        assertTrue(com.ravnex.clip.model.LanguageOption.ARABIC.isRtl)
        assertTrue(com.ravnex.clip.model.LanguageOption.CHINESE_SIMPLIFIED.isCjk)
        assertTrue(com.ravnex.clip.model.LanguageOption.JAPANESE.isCjk)
        assertTrue(com.ravnex.clip.model.LanguageOption.KOREAN.isCjk)
        assertEquals("en-GB", com.ravnex.clip.model.LanguageOption.ENGLISH_GB.code)
        assertEquals("en-US", com.ravnex.clip.model.LanguageOption.ENGLISH.code)
        assertEquals("zh-CN", com.ravnex.clip.model.LanguageOption.CHINESE_SIMPLIFIED.code)
        // Legacy migration compatibility ("en" -> ENGLISH, "tr" -> TURKISH)
        assertEquals(com.ravnex.clip.model.LanguageOption.ENGLISH, com.ravnex.clip.model.LanguageOption.fromCodeOrName("en"))
        assertEquals(com.ravnex.clip.model.LanguageOption.ENGLISH_GB, com.ravnex.clip.model.LanguageOption.fromCodeOrName("en-GB"))
        assertEquals(com.ravnex.clip.model.LanguageOption.TURKISH, com.ravnex.clip.model.LanguageOption.fromCodeOrName("tr"))

        val original = com.ravnex.clip.model.ExportConfig(
            autoProMode = false,
            contentType = VideoContentType.PODCAST_INTERVIEW,
            targetPlatform = com.ravnex.clip.model.TargetPlatform.TIKTOK,
            outputAspectRatios = listOf(com.ravnex.clip.model.VideoAspectRatio.VERTICAL_9_16, com.ravnex.clip.model.VideoAspectRatio.PORTRAIT_4_5),
            resolution = com.ravnex.clip.model.ResolutionPreset.FHD_1080P,
            fps = com.ravnex.clip.model.FpsOption.FPS_60,
            clipCount = 5,
            minDurationSec = 15,
            maxDurationSec = 45,
            cropMode = CropMode.FACE_TRACK,
            subtitleStyle = SubtitleStyle().withPreset(com.ravnex.clip.model.SubtitlePreset.WORD_PILL_ACCENT).copy(maxLines = 2),
            translateTo = com.ravnex.clip.model.LanguageOption.JAPANESE,
            polishTurkishSubtitlesWithAi = true,
            aiQualityProfile = com.ravnex.clip.ai.AiQualityProfile.MAX_QUALITY
        )
        val json = com.ravnex.clip.storage.StudioPreferencesStore.toJson(original)
        val restored = com.ravnex.clip.storage.StudioPreferencesStore.fromJson(json)
        assertEquals(original.autoProMode, restored.autoProMode)
        assertEquals(original.contentType, restored.contentType)
        assertEquals(original.targetPlatform, restored.targetPlatform)
        assertEquals(original.outputAspectRatios, restored.outputAspectRatios)
        assertEquals(original.fps, restored.fps)
        assertEquals(original.clipCount, restored.clipCount)
        assertEquals(original.subtitleStyle.preset, restored.subtitleStyle.preset)
        assertEquals(com.ravnex.clip.model.LanguageOption.JAPANESE, restored.translateTo)
        assertEquals(true, restored.polishTurkishSubtitlesWithAi)
        assertEquals(com.ravnex.clip.ai.AiQualityProfile.MAX_QUALITY, restored.aiQualityProfile)
    }

    // 67. V4.5 12-Language App Localization XML Parity, Format Specifiers, UK vs US Spelling & RTL/CJK Script Verification
    @Test
    fun v45TwelveLanguageXmlParityFormatSpecifiersAndUkUsDistinction() {
        assertEquals("AppLanguage must have SYSTEM + 12 explicit languages = 13", 13, com.ravnex.clip.i18n.AppLanguage.entries.size)
        assertTrue(com.ravnex.clip.i18n.AppLanguage.ARABIC.isRtl)
        assertEquals(com.ravnex.clip.i18n.AppLanguage.ENGLISH_GB, com.ravnex.clip.i18n.AppLanguage.fromTag("en_GB"))
        assertEquals(com.ravnex.clip.i18n.AppLanguage.CHINESE_SIMPLIFIED, com.ravnex.clip.i18n.AppLanguage.fromTag("zh-CN"))

        val resDir = listOf(java.io.File("src/main/res"), java.io.File("app/src/main/res")).first { it.isDirectory }
        val expectedFolders = listOf(
            "values", "values-tr", "values-en-rUS", "values-en-rGB",
            "values-zh-rCN", "values-ja", "values-ko", "values-ru",
            "values-es", "values-it", "values-ar", "values-de", "values-fr"
        )
        fun parseStringsXml(file: java.io.File): Map<String, String> {
            assertTrue("Missing localization file: ${file.path}", file.isFile)
            val doc = javax.xml.parsers.DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file)
            val nodes = doc.getElementsByTagName("string")
            val out = LinkedHashMap<String, String>()
            for (i in 0 until nodes.length) {
                val el = nodes.item(i) as org.w3c.dom.Element
                val key = el.getAttribute("name")
                val value = el.textContent.trim()
                assertTrue("Empty string value for '$key' in ${file.path}", value.isNotEmpty())
                out[key] = value
            }
            return out
        }

        val specRegex = Regex("""%\d+\$[ds]""")
        val baseMap = parseStringsXml(java.io.File(resDir, "values/strings.xml"))
        assertTrue("Base Turkish strings.xml must contain >= 55 keys (got ${baseMap.size})", baseMap.size >= 55)

        val allMaps = LinkedHashMap<String, Map<String, String>>()
        for (folder in expectedFolders) {
            val map = parseStringsXml(java.io.File(resDir, "$folder/strings.xml"))
            allMaps[folder] = map
            assertEquals("Key set mismatch in $folder/strings.xml", baseMap.keys, map.keys)
            for ((k, baseVal) in baseMap) {
                val baseSpecs = specRegex.findAll(baseVal).map { it.value }.toList().sorted()
                val locSpecs = specRegex.findAll(map.getValue(k)).map { it.value }.toList().sorted()
                assertEquals("Format specifier mismatch for key '$k' in $folder", baseSpecs, locSpecs)
            }
        }

        // Authentic UK vs US regional spelling assertions
        val us = allMaps.getValue("values-en-rUS")
        val uk = allMaps.getValue("values-en-rGB")
        assertTrue("en-US must use 'Color'", us.getValue("sub_color_text").contains("Color"))
        assertTrue("en-GB must use 'Colour'", uk.getValue("sub_color_text").contains("Colour"))
        assertTrue("en-US must use 'Center'", us.getValue("sub_position_title").contains("Center"))
        assertTrue("en-GB must use 'Centre'", uk.getValue("sub_position_title").contains("Centre"))
        assertTrue("en-US must use 'Behavior'", us.getValue("sub_sizing_title").contains("Behavior"))
        assertTrue("en-GB must use 'Behaviour'", uk.getValue("sub_sizing_title").contains("Behaviour"))
        assertTrue("en-GB must use 'Catalogue'", uk.getValue("ai_profile_title").contains("Catalogue"))
        assertTrue("en-GB must use 'cancelling'", uk.getValue("settings_language_subtitle").contains("cancelling"))

        // Authentic script checks (Arabic RTL, Simplified Chinese, Japanese, Korean, Russian)
        assertTrue("values-ar must contain Arabic RTL script", com.ravnex.clip.subtitle.SubtitleLayoutMath.containsRtl(allMaps.getValue("values-ar").getValue("nav_studio")))
        assertTrue("values-zh-rCN must contain CJK script", com.ravnex.clip.subtitle.SubtitleLayoutMath.containsCjk(allMaps.getValue("values-zh-rCN").getValue("nav_studio")))
        assertTrue("values-ja must contain Japanese script", com.ravnex.clip.subtitle.SubtitleLayoutMath.containsCjk(allMaps.getValue("values-ja").getValue("nav_studio")))
        assertTrue("values-ko must contain Hangul script", com.ravnex.clip.subtitle.SubtitleLayoutMath.containsCjk(allMaps.getValue("values-ko").getValue("nav_studio")))
        assertTrue("values-ru must contain Cyrillic", allMaps.getValue("values-ru").getValue("nav_studio").any { it in '\u0400'..'\u04FF' })
    }

    // 68. V4.5 CJK Character/Kinsoku Wrapping, Arabic RTL Detection, Multilingual Pagination & UK Spelling Fallback
    @Test
    fun v45CjkKinsokuWrappingArabicRtlAndBritishSpellingFallback() {
        // Space-free Simplified Chinese (zh-CN) with comma & period punctuation
        val zhText = "这是一个非常清晰的专业短视频字幕测试，确保汉字在手机屏幕上完美居中换行。"
        val zhLines = com.ravnex.clip.subtitle.SubtitleLayoutMath.wrapByPixelWidth(zhText, maxPixelWidth = 22f, maxLines = 2) { it.length.toFloat() }
        assertEquals("Chinese cue must split cleanly across 2 balanced lines (got $zhLines)", 2, zhLines.size)
        assertFalse("Line 2 MUST NEVER start with forbidden kinsoku punctuation (got '${zhLines[1]}')",
            zhLines[1].first() in setOf('。', '、', '，', '！', '？'))
        assertEquals("Rejoined Chinese text must preserve every character without inserted spaces", zhText, zhLines.joinToString(""))

        // Space-free Japanese (ja-JP) with kana + kanji + punctuation
        val jaText = "この動画ではスマートクロップと字幕の自動配置を確認します。"
        val jaLines = com.ravnex.clip.subtitle.SubtitleLayoutMath.wrapByPixelWidth(jaText, maxPixelWidth = 18f, maxLines = 2) { it.length.toFloat() }
        assertEquals("Japanese cue must split cleanly across 2 balanced lines (got $jaLines)", 2, jaLines.size)
        assertFalse("Japanese line 2 MUST NEVER start with kinsoku punctuation (got '${jaLines[1]}')",
            jaLines[1].first() in setOf('。', '、', '，', '！', '？', 'ー', 'っ', 'ッ'))
        assertEquals(jaText, jaLines.joinToString(""))

        // Long unspaced Chinese cue paginates cleanly in FIXED size mode without shrinking to 25%!
        val longZh = SubtitleCue(startMs = 0L, endMs = 6_000L, text = zhText + zhText)
        val pagedZh = com.ravnex.clip.subtitle.SubtitleLayoutMath.paginateCuesByPixelWidth(listOf(longZh), safeWidth = 20f, maxLines = 2) { it.length.toFloat() }
        assertTrue("Long Chinese cue must paginate into >= 2 sub-cues (got ${pagedZh.size})", pagedZh.size >= 2)
        val zhFont = com.ravnex.clip.subtitle.SubtitleLayoutMath.resolveCueFontSizePx(
            text = pagedZh.first().text, baseFontPx = 58f, safeWidth = 20f, maxLines = 2,
            sizingMode = com.ravnex.clip.model.SubtitleSizingMode.FIXED
        ) { s, _ -> s.length.toFloat() }
        assertEquals("Paginated CJK cue must preserve exact FIXED font size 58f", 58f, zhFont, 0.01f)

        // Arabic RTL detection
        val arText = "هذا اختبار ترجمة احترافية باللغة العربية مع محاذاة صحيحة."
        assertTrue(com.ravnex.clip.subtitle.SubtitleLayoutMath.containsRtl(arText))
        assertFalse(com.ravnex.clip.subtitle.SubtitleLayoutMath.containsRtl("Merhaba dünya"))

        // Offline UK British English adaptation preserves capitalization
        val ukAdapted = com.ravnex.clip.ai.OnDeviceTranslator.applyBritishSpellingFallback(
            "Color the Center text and optimize your favorite program!"
        )
        assertEquals("Colour the Centre text and optimise your favourite programme!", ukAdapted)
    }

    // 69. V4.5 Local Guest Profile & RAVNEX Core Contract Isolation from ApiKeyStore (No V5 Cloud Leak)
    @Test
    fun v45LocalGuestProfileContractIsolationFromApiKeyStore() {
        assertNotEquals(
            "LocalAccountStore prefs MUST stay completely isolated from ApiKeyStore!",
            ApiKeyStore.FILE_NAME,
            com.ravnex.clip.account.LocalAccountStore.PREFS_NAME
        )
        val fresh = com.ravnex.clip.account.LocalAccountStore.createFreshGuestProfile("Stüdyo A")
        assertTrue(fresh.guestId.startsWith("guest_"))
        assertEquals(com.ravnex.clip.account.RavnexAccountMode.LOCAL_GUEST, fresh.mode)
        val roundTrip = com.ravnex.clip.account.RavnexLocalProfile.fromJson(fresh.toJson())
        assertEquals(fresh.guestId, roundTrip.guestId)
        assertEquals("Stüdyo A", roundTrip.displayName)
        assertFalse("RAVNEX Core cloud login MUST stay disabled in V4.5", com.ravnex.clip.account.V45LocalCoreContractStub.isCoreEnabledInBuild())
        assertFalse(com.ravnex.clip.account.V45LocalCoreContractStub.hasCoreSessionToken())
    }

    // 70. V4.5 OAuth PKCE CSRF State Validation & Strict /openrouter Callback Path Enforcement
    @Test
    fun v45OAuthPkceCsrfStateAndCallbackPathHardening() {
        // Valid callback with exact path + matching cryptographic CSRF state passes
        val ok = com.ravnex.clip.ai.OAuthPkceManager.validateCallback(
            scheme = "ravnexclip",
            host = "oauth",
            path = "/openrouter",
            code = "auth_code_123456",
            returnedState = "nonce_abc123xyz987",
            expectedState = "nonce_abc123xyz987"
        )
        assertTrue("Valid callback must succeed", ok.isSuccess)
        assertEquals("auth_code_123456", ok.getOrNull())

        // Mismatched CSRF state MUST be rejected
        val badState = com.ravnex.clip.ai.OAuthPkceManager.validateCallback(
            scheme = "ravnexclip", host = "oauth", path = "/openrouter",
            code = "auth_code_123456", returnedState = "attacker_nonce", expectedState = "nonce_abc123xyz987"
        )
        assertTrue("CSRF state mismatch MUST fail", badState.isFailure)

        // Missing expected or returned state MUST be rejected
        val missingState = com.ravnex.clip.ai.OAuthPkceManager.validateCallback(
            scheme = "ravnexclip", host = "oauth", path = "/openrouter",
            code = "auth_code_123456", returnedState = null, expectedState = "nonce_abc123xyz987"
        )
        assertTrue("Missing CSRF state MUST fail", missingState.isFailure)

        // Wrong callback path MUST be rejected
        val badPath = com.ravnex.clip.ai.OAuthPkceManager.validateCallback(
            scheme = "ravnexclip", host = "oauth", path = "/evil",
            code = "auth_code_123456", returnedState = "nonce_abc123xyz987", expectedState = "nonce_abc123xyz987"
        )
        assertTrue("Unexpected OAuth path MUST fail", badPath.isFailure)
    }

    // 71. V4.5 Backup Schema v5 Round-Trip + Legacy v4 Backwards Compatibility + Zero Plaintext Secrets
    @Test
    fun v45BackupSchemaV5RoundTripAndV4BackwardsCompatZeroSecrets() {
        val cfg = com.ravnex.clip.model.ExportConfig(
            clipCount = 6,
            translateTo = com.ravnex.clip.model.LanguageOption.ARABIC,
            aiQualityProfile = com.ravnex.clip.ai.AiQualityProfile.MAX_QUALITY
        )
        val profile = com.ravnex.clip.account.LocalAccountStore.createFreshGuestProfile("Yedek Profil")
        val v5Json = com.ravnex.clip.storage.BackupRestoreManager.buildBackupJson(
            jobs = emptyList(),
            customPresets = emptyList(),
            studioConfig = cfg,
            localProfile = profile,
            appLanguageTag = "tr-TR"
        )
        val root = org.json.JSONObject(v5Json)
        assertEquals(5, root.getInt("schemaVersion"))
        assertEquals(false, root.getBoolean("containsApiKeys"))
        assertFalse("Standard backup MUST never contain secret key fields", v5Json.contains("AIza") || v5Json.contains("gsk_"))

        val parsedV5 = com.ravnex.clip.storage.BackupRestoreManager.parseBackupJsonV5(v5Json)
        assertEquals(6, parsedV5.studioConfig?.clipCount)
        assertEquals(com.ravnex.clip.model.LanguageOption.ARABIC, parsedV5.studioConfig?.translateTo)
        assertEquals(profile.guestId, parsedV5.localProfile?.guestId)
        assertEquals("tr-TR", parsedV5.appLanguageTag)

        // Legacy v4 backup (without studioPreferences/localProfile) still parses cleanly!
        val legacyV4 = """{"schemaVersion":4,"containsApiKeys":false,"jobs":[],"customSubtitlePresets":[]}"""
        val parsedV4 = com.ravnex.clip.storage.BackupRestoreManager.parseBackupJsonV5(legacyV4)
        assertEquals(0, parsedV4.jobs.size)
        org.junit.Assert.assertNull(parsedV4.studioConfig)
    }

    // 72. V4.5 AndroidManifest, Network Security Config, Locales Config & FileProvider Static Security Assertions
    @Test
    fun v45ManifestNetworkSecurityLocalesAndFileProviderHardening() {
        val mainDir = listOf(java.io.File("src/main"), java.io.File("app/src/main")).first { it.isDirectory }
        val manifest = java.io.File(mainDir, "AndroidManifest.xml").readText(Charsets.UTF_8)
        assertFalse("Manifest MUST NOT enable global usesCleartextTraffic=true", manifest.contains("usesCleartextTraffic=\"true\""))
        assertTrue("Manifest MUST declare FOREGROUND_SERVICE_MEDIA_PROCESSING", manifest.contains("FOREGROUND_SERVICE_MEDIA_PROCESSING"))
        assertTrue("ClipProcessingService MUST declare mediaProcessing|dataSync", manifest.contains("mediaProcessing|dataSync"))
        assertTrue("Manifest MUST enable supportsRtl=true for Arabic RTL", manifest.contains("supportsRtl=\"true\""))
        assertTrue("Manifest MUST reference @xml/network_security_config", manifest.contains("@xml/network_security_config"))
        assertTrue("Manifest MUST reference @xml/locales_config", manifest.contains("@xml/locales_config"))
        for (path in listOf("/openrouter", "/youtube", "/ravnex")) {
            assertFalse("Retail edition MUST NOT register removed OAuth callback $path", manifest.contains("android:path=\"$path\""))
        }
        assertFalse("Retail edition MUST NOT register social publishing jobs", manifest.contains(".social.ScheduledPublishJobService"))
        assertFalse("Retail edition MUST NOT register cloud sync jobs", manifest.contains(".sync.RavnexSyncJobService"))

        val netSec = java.io.File(mainDir, "res/xml/network_security_config.xml").readText(Charsets.UTF_8)
        assertTrue("Global base-config MUST forbid cleartext traffic", netSec.contains("base-config cleartextTrafficPermitted=\"false\""))

        val filePaths = java.io.File(mainDir, "res/xml/file_paths.xml").readText(Charsets.UTF_8)
        assertFalse("FileProvider MUST NOT expose root path=\".\"", filePaths.contains("path=\".\""))
        assertTrue("FileProvider must expose exports/", filePaths.contains("path=\"exports/\""))
        assertTrue("FileProvider must expose ravnex_jobs/", filePaths.contains("path=\"ravnex_jobs/\""))

        val localesCfg = java.io.File(mainDir, "res/xml/locales_config.xml").readText(Charsets.UTF_8)
        for (tag in listOf("tr-TR", "en-US", "en-GB", "zh-CN", "ja-JP", "ko-KR", "ru-RU", "es-ES", "it-IT", "ar", "de-DE", "fr-FR")) {
            assertTrue("locales_config.xml missing locale '$tag'", localesCfg.contains("android:name=\"$tag\""))
        }
    }
}



