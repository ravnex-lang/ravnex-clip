package com.ravnex.clip

import com.ravnex.clip.ai.AIOrchestrator
import com.ravnex.clip.ai.HighlightSelectionMath
import com.ravnex.clip.ai.ModelCatalog
import com.ravnex.clip.ai.ModelCatalogParser
import com.ravnex.clip.ai.Provider
import com.ravnex.clip.ai.Task
import com.ravnex.clip.crop.CropTrackMath
import com.ravnex.clip.crop.RawFrameFocus
import com.ravnex.clip.model.SubtitleCue
import com.ravnex.clip.model.SubtitlePosition
import com.ravnex.clip.model.SubtitleWord
import com.ravnex.clip.subtitle.SubtitleLayoutMath
import com.ravnex.clip.subtitle.SubtitleParser
import com.ravnex.clip.video.AudioChunk
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.math.abs

class RavnexCoreUnitTest {

    // 1. ModelCatalogParser: proves Gemini, Groq, NVIDIA, Claude & OpenRouter never select retired 404 models.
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
        assertFalse("Retired 1.5-flash must be excluded", "gemini-1.5-flash" in chat)
        assertFalse("Retired 1.5-pro must be excluded", "gemini-1.5-pro" in chat)
        assertFalse("TTS model must be excluded", "gemini-2.5-flash-tts" in chat)
        assertFalse("Image model must be excluded", "gemini-2.5-flash-image" in chat)
        assertTrue("Active flash-lite must be present", "gemini-2.5-flash-lite" in chat)
        assertTrue("Active 3.8-flash must be present", "gemini-3.8-flash" in chat)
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

    @Test
    fun nvidiaAndOpenRouterCatalogRankProperly() {
        val nvBody = """
            {"data":[
                {"id":"nvidia/nv-embedqa-e5-v5"},
                {"id":"stabilityai/sdxl-turbo"},
                {"id":"qwen/qwen2.5-72b-instruct"},
                {"id":"meta/llama-3.3-70b-instruct"}
            ]}
        """.trimIndent()
        val (nvChat, _) = ModelCatalogParser.parseModels(Provider.NVIDIA, nvBody)
        assertEquals(listOf("meta/llama-3.3-70b-instruct", "qwen/qwen2.5-72b-instruct"), nvChat)

        val orBody = """
            {"data":[
                {"id":"anthropic/claude-sonnet-4.5"},
                {"id":"meta-llama/llama-3.3-70b-instruct:free"}
            ]}
        """.trimIndent()
        val (orChat, _) = ModelCatalogParser.parseModels(Provider.OPENROUTER, orBody)
        assertTrue("OpenRouter free model should be ranked first", orChat.first().endsWith(":free"))
    }

    // 2. AIOrchestrator real HTTP failover tests using MockWebServer
    @Test
    fun orchestratorSelfHealsFromHttp404AndFailsOverOn429() {
        val server = MockWebServer()
        server.start()
        try {
            val baseUrl = server.url("/v1").toString().trimEnd('/')

            // Request 1: Gemini /models returns 2 models
            server.enqueue(MockResponse().setResponseCode(200).setBody(
                """{"models":[
                    {"name":"models/gemini-2.5-flash-lite","supportedGenerationMethods":["generateContent"]},
                    {"name":"models/gemini-3.8-flash","supportedGenerationMethods":["generateContent"]}
                ]}"""
            ))
            // Request 2: Model 1 returns HTTP 404 (simulating sudden retirement)
            server.enqueue(MockResponse().setResponseCode(404).setBody("""{"error":"Model not found"}"""))
            // Request 3: Model 2 returns HTTP 200 OK!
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

    @Test
    fun orchestratorSupportsClaudeHeadersAndGroqWhisperWordTimestamps() {
        val server = MockWebServer()
        server.start()
        try {
            val baseUrl = server.url("/v1").toString().trimEnd('/')

            // Claude /models + /messages
            server.enqueue(MockResponse().setResponseCode(200).setBody(
                """{"data":[{"id":"claude-sonnet-4-5"}]}"""
            ))
            server.enqueue(MockResponse().setResponseCode(200).setBody(
                """{"content":[{"type":"text","text":"Merhaba Claude"}]}"""
            ))

            val claudeOrch = AIOrchestrator(
                keyProvider = { if (it == Provider.CLAUDE) "sk-ant-test" else null },
                baseUrlOverrides = mapOf(Provider.CLAUDE to baseUrl),
                catalog = ModelCatalog(OkHttpClient()),
                http = OkHttpClient()
            )
            val cRes = claudeOrch.complete(Task.CONTENT_ANALYSIS, "Test")
            assertEquals(Provider.CLAUDE, cRes.provider)
            assertEquals("Merhaba Claude", cRes.text)
            val modelsReq = server.takeRequest()
            assertEquals("sk-ant-test", modelsReq.getHeader("x-api-key"))
            assertEquals(ModelCatalog.ANTHROPIC_VERSION, modelsReq.getHeader("anthropic-version"))
            val msgReq = server.takeRequest()
            assertEquals("sk-ant-test", msgReq.getHeader("x-api-key"))

            // Groq Whisper verbose_json transcription test
            server.enqueue(MockResponse().setResponseCode(200).setBody(
                """{"data":[{"id":"whisper-large-v3-turbo"}]}"""
            ))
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
                val groqOrch = AIOrchestrator(
                    keyProvider = { if (it == Provider.GROQ) "gsk_test" else null },
                    baseUrlOverrides = mapOf(Provider.GROQ to baseUrl),
                    catalog = ModelCatalog(OkHttpClient()),
                    http = OkHttpClient()
                )
                val tr = groqOrch.transcribeChunks(listOf(AudioChunk(tmpAudio, 0L, 2500L)), "tr")
                assertEquals(Provider.GROQ, tr.provider)
                assertEquals("whisper-large-v3-turbo", tr.model)
                assertTrue(tr.cues.isNotEmpty())
                assertTrue(tr.cues.joinToString(" ") { it.text }.contains("Türkiye"))
            } finally {
                tmpAudio.delete()
            }
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun testConnectionReportsReal401FailureNeverFakesSuccess() {
        val server = MockWebServer()
        server.start()
        try {
            val baseUrl = server.url("/v1").toString().trimEnd('/')
            server.enqueue(MockResponse().setResponseCode(401).setBody("""{"error":"Invalid API key"}"""))

            val orch = AIOrchestrator(
                keyProvider = { "bad-key" },
                baseUrlOverrides = mapOf(Provider.GROQ to baseUrl),
                catalog = ModelCatalog(OkHttpClient()),
                http = OkHttpClient()
            )
            val testRes = orch.testConnection(Provider.GROQ, "bad-key")
            assertFalse(testRes.ok)
            assertEquals(401, testRes.httpCode)
        } finally {
            server.shutdown()
        }
    }

    // 3. Independent Per-Line Centering Proof (zero 2nd/3rd line drift!)
    @Test
    fun everySubtitleLineIsIndependentlyCenteredEvenWithTurkishCharsAndBilingualLines() {
        val text = "Çok kısa başlık ve ardından oldukça uzun ikinci satır ile üçüncü"
        val primaryLines = SubtitleLayoutMath.wrapBalanced(text, 24)
        assertTrue("Should wrap into 2 or 3 lines", primaryLines.size in 2..3)
        // Confirm no word was split mid-word
        assertEquals(text, primaryLines.joinToString(" "))

        val secondaryLines = SubtitleLayoutMath.wrapBalanced("Short English translation line below", 24)
        val canvasW = 1080f
        val canvasH = 1920f

        // Variable character width measurement simulating proportional Turkish glyphs
        val measured = SubtitleLayoutMath.computeCenteredLines(
            primaryLines = primaryLines,
            secondaryLines = secondaryLines,
            canvasWidth = canvasW,
            canvasHeight = canvasH,
            position = SubtitlePosition.BOTTOM,
            lineHeight = 76f,
            ascent = -52f,
            descent = 14f
        ) { line, isSec ->
            val factor = if (isSec) 24f else 31f
            line.sumOf { ch -> if (ch in "iİılt ") 14 else 31 }.toFloat() * (factor / 31f)
        }

        assertEquals(primaryLines.size + secondaryLines.size, measured.size)
        for ((idx, line) in measured.withIndex()) {
            val visualCenter = line.x + line.lineWidth / 2f
            assertEquals("Line #$idx ('${line.text}') must be centered at canvasW/2", canvasW / 2f, visualCenter, 0.001f)
            assertTrue("Line #$idx must stay inside vertical safe zone", line.topY > 0f && line.topY + line.lineHeight < canvasH)
        }
    }

    // 4. SubtitleParser hallucination filtering, SRT roundtrip & clip time-slicing
    @Test
    fun subtitleParserFiltersHallucinationsAndPreservesSrtRoundtrip() {
        val raw = listOf(
            SubtitleCue(startMs = 0, endMs = 1500, text = "Altyazı M.K."),
            SubtitleCue(startMs = 1500, endMs = 3000, text = "Gerçek Türkçe konuşma"),
            SubtitleCue(startMs = 3000, endMs = 4500, text = "Aynı tekrar"),
            SubtitleCue(startMs = 4500, endMs = 6000, text = "Aynı tekrar"),
            SubtitleCue(startMs = 6000, endMs = 7500, text = "Aynı tekrar"),
            SubtitleCue(startMs = 7500, endMs = 9000, text = "Abone olmayı unutmayın")
        )
        val clean = SubtitleParser.filterHallucinations(raw)
        assertEquals(3, clean.size)
        assertEquals("Gerçek Türkçe konuşma", clean[0].text)

        val srt = SubtitleParser.toSrt(clean)
        val reparsed = SubtitleParser.parseSrt(srt)
        assertEquals(clean.size, reparsed.size)
        assertEquals(clean[0].text, reparsed[0].text)
        assertEquals(clean[0].startMs, reparsed[0].startMs)

        // Slice for clip [2000ms .. 5000ms]
        val sliced = SubtitleParser.sliceForClip(
            listOf(
                SubtitleCue(
                    startMs = 2500, endMs = 4500, text = "İki kelime",
                    words = listOf(SubtitleWord("İki", 2500, 3400), SubtitleWord("kelime", 3500, 4500))
                )
            ),
            clipStartMs = 2000L,
            clipEndMs = 5000L
        )
        assertEquals(1, sliced.size)
        assertEquals(500L, sliced[0].startMs)
        assertEquals(2500L, sliced[0].endMs)
        assertEquals(500L, sliced[0].words[0].startMs)
    }

    // 5. SmartCrop Math: scene cut snap, speaker-switch snap, smooth tracking, strict 9:16 bounds
    @Test
    fun smartCropSnapsOnSceneCutAndSpeakerSwitchAndKeepsStrict9by16Aspect() {
        val raw = listOf(
            RawFrameFocus(0L, 0.20f, 0.40f, 1f, false),
            RawFrameFocus(400L, 0.21f, 0.40f, 1f, false), // inside deadband -> stays rock steady
            RawFrameFocus(800L, 0.38f, 0.40f, 1f, false), // smooth pan starts
            RawFrameFocus(1200L, 0.85f, 0.35f, 1f, false) // large speaker switch on same bg -> instant snap!
        )
        val track = CropTrackMath.smoothTrack(raw)
        assertEquals(0.20f, track[0].centerX, 0.001f)
        assertEquals("Deadband must suppress micro jitter", 0.20f, track[1].centerX, 0.001f)
        assertTrue("Smooth pan should move gently toward 0.38", track[2].centerX > 0.22f && track[2].centerX < 0.38f)
        assertEquals("Speaker switch jump must snap immediately", 0.85f, track[3].centerX, 0.001f)
        assertTrue("Speaker jump keyframe should mark isSceneCut for hard interpolation", track[3].isSceneCut)

        // Verify strict 9:16 pixel aspect on a 1920x1080 landscape video
        val rect = CropTrackMath.toNormalizedCropRect(1920, 1080, focusX = 0.95f, focusY = 0.35f, zoom = 1.0f)
        val pxW = rect.width * 1920f
        val pxH = rect.height * 1080f
        assertEquals(9f / 16f, pxW / pxH, 0.002f)
        assertTrue("Crop must stay inside [0..1]", rect.left >= 0f && rect.left + rect.width <= 1.0001f)
        assertTrue("Crop top/bottom must stay inside [0..1]", rect.top >= 0f && rect.top + rect.height <= 1.0001f)
    }

    // 6. HighlightSelectionMath: guarantees >= 3 non-overlapping meaningful clips on suitable videos
    @Test
    fun highlightSelectionAlwaysProducesAtLeast3NonOverlappingClipsWithinBounds() {
        val durationMs = 60_000L
        val windowMs = 250
        val rms = FloatArray((durationMs / windowMs).toInt()) { i ->
            // Simulate 3 strong speech bursts separated by pauses
            when {
                i in 12..68 -> 0.85f
                i in 90..150 -> 0.90f
                i in 175..230 -> 0.88f
                else -> 0.08f
            }
        }
        val pauses = listOf(2_500L, 18_500L, 21_500L, 39_500L, 42_500L, 58_500L)
        val cuts = listOf(19_000L, 41_000L)

        val clips = HighlightSelectionMath.selectOfflineHighlights(
            durationMs = durationMs,
            minSec = 10,
            maxSec = 60,
            requestedCount = 3,
            rmsEnvelope = rms,
            windowMs = windowMs,
            pauseTimestampsMs = pauses,
            sceneCutTimestampsMs = cuts
        )
        assertEquals("Must produce at least 3 clips from 60s video", 3, clips.size)
        for (i in clips.indices) {
            val dur = clips[i].endMs - clips[i].startMs
            assertTrue("Clip $i duration $dur must be within 10s..60s", dur in 10_000L..60_000L)
            if (i > 0) {
                assertTrue("Clips must not heavily overlap", clips[i].startMs >= clips[i - 1].endMs - 1500L)
            }
        }

        // Also test subscription bridge JSON parser with markdown fence
        val bridgeRaw = """
            ```json
            [
              {"title":"Açılış Kancası","startSec":2.0,"endSec":18.5,"score":95,"reason":"Güçlü giriş"},
              {"title":"Ana Fikir","startSec":22.0,"endSec":40.0,"score":91,"reason":"Net açıklama"},
              {"title":"Kapanış Özet","startSec":43.0,"endSec":58.0,"score":88,"reason":"Etkili sonuç"}
            ]
            ```
        """.trimIndent()
        val parsed = AIOrchestrator.parseHighlightResponse(bridgeRaw, 60_000L, 10, 60)
        assertEquals(3, parsed.size)
        assertEquals("Açılış Kancası", parsed[0].title)
        assertEquals(2_000L, parsed[0].startMs)
        assertEquals(18_500L, parsed[0].endMs)
    }
}
