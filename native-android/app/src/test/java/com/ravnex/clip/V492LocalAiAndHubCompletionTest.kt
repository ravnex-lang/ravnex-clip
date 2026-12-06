package com.ravnex.clip

import com.ravnex.clip.ai.AIOrchestrator
import com.ravnex.clip.ai.AllProvidersFailedException
import com.ravnex.clip.ai.CostTier
import com.ravnex.clip.ai.ModelCatalog
import com.ravnex.clip.ai.ModelCatalogParser
import com.ravnex.clip.ai.Provider
import com.ravnex.clip.ai.Task
import com.ravnex.clip.ai.hub.AiExecutionPolicy
import com.ravnex.clip.ai.hub.AiHubRouter
import com.ravnex.clip.modelcenter.LocalModelRuntime
import com.ravnex.clip.modelcenter.LocalWhisperEngine
import com.ravnex.clip.modelcenter.LocalWhisperJsonParser
import com.ravnex.clip.modelcenter.MlKitGenAiEngine
import com.ravnex.clip.modelcenter.MlKitGenAiFeatureState
import com.ravnex.clip.modelcenter.ModelCenterCatalog
import com.ravnex.clip.modelcenter.ModelDownloadManager
import com.ravnex.clip.modelcenter.ModelLifecycleStage
import com.ravnex.clip.modelcenter.OnDeviceAudioVad
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.math.PI
import kotlin.math.sin

/**
 * V4.9+ Completion (4.9.2) M2 Regression Suite (A05 + A06):
 *  - Real Silero VAD v5.1.2 ONNX Runtime inference via `ai.onnxruntime.OrtSession` (with deterministic fallback)
 *  - LocalWhisperJsonParser BPE token -> word timestamp reconstruction, hallucination filter & provenance tagging
 *  - ModelCenterCatalog pinned SHA-256 verification for Whisper GGML & Silero VAD + 6-state lifecycle transitions
 *  - AIOrchestrator live AiHubRouter enforcement, strict Vision modality gating, secret redaction & Qwen/HuggingFace adapters
 */
class V492LocalAiAndHubCompletionTest {

    @Test
    fun sileroVadV5OnnxRuntimeExecutesRealInferenceWhenModelPresentAndFallsBackHonestlyWhenAbsent() {
        val sr = 16_000
        val pcm = ShortArray(sr * 4)
        // Generate multi-harmonic speech-like burst at 0.8s..2.6s surrounded by silence
        for (i in (sr * 0.8).toInt() until (sr * 2.6).toInt()) {
            val t = i.toDouble() / sr
            val sig = 0.55 * sin(2.0 * PI * 180.0 * t) + 0.30 * sin(2.0 * PI * 540.0 * t) + 0.15 * sin(2.0 * PI * 1100.0 * t)
            pcm[i] = (sig * 16_000.0).toInt().coerceIn(-32767, 32767).toShort()
        }

        // 1. Without ONNX file -> honest deterministic fallback
        val fallbackRes = OnDeviceAudioVad.detectSpeechSegmentsWithEngine(pcm, sileroModelFile = null)
        assertFalse(fallbackRes.usedOnnx)
        assertEquals(OnDeviceAudioVad.BACKEND_ENERGY_FALLBACK, fallbackRes.backendTag)
        assertTrue("Energy VAD should detect speech burst", fallbackRes.segments.isNotEmpty())

        // 2. With REAL downloaded Silero VAD v5.1.2 ONNX model -> executes real OrtSession inference!
        val realSilero = File("/tmp/silero_vad_v5.1.2.onnx")
        if (realSilero.isFile && realSilero.length() > 1_000_000L) {
            assertEquals(ModelCenterCatalog.SILERO_VAD_V512_SHA256, ModelDownloadManager.computeSha256(realSilero))
            val onnxRes = OnDeviceAudioVad.detectSpeechSegmentsWithEngine(pcm, sileroModelFile = realSilero)
            assertTrue("Expected real Silero ONNX execution (fallback=${onnxRes.fallbackNoteTr})", onnxRes.usedOnnx)
            assertEquals(OnDeviceAudioVad.BACKEND_SILERO_ONNX, onnxRes.backendTag)
            assertEquals(pcm.size / 512, onnxRes.onnxFramesEvaluated)
        }

        // 3. Pure Silero AudioAnalysisResult refinement attenuates intro noise & derives clean pauses
        val baseAudio = com.ravnex.clip.video.AudioAnalysisResult(
            windowMs = 100,
            rmsEnvelope = FloatArray(40) { 0.8f },
            pauseTimestampsMs = emptyList(),
            hasSpeechEnergy = true
        )
        val synthVad = com.ravnex.clip.modelcenter.VadExecutionResult(
            segments = listOf(
                com.ravnex.clip.modelcenter.SpeechActivitySegment(1000L, 1800L, 0.7f),
                com.ravnex.clip.modelcenter.SpeechActivitySegment(2400L, 3500L, 0.75f)
            ),
            backendTag = OnDeviceAudioVad.BACKEND_SILERO_ONNX,
            usedOnnx = true,
            onnxFramesEvaluated = 125
        )
        val refined = OnDeviceAudioVad.refineAudioAnalysisWithVad(baseAudio, synthVad)
        assertEquals(OnDeviceAudioVad.BACKEND_SILERO_ONNX, refined.vadBackend)
        assertTrue("Intro music/noise before 1000ms must be attenuated", refined.rmsEnvelope[2] <= 0.15f)
        assertEquals("Active speech bin remains full strength", 0.8f, refined.rmsEnvelope[14], 0.001f)
        assertEquals("Inter-speech pause derived at midpoint 2100ms", listOf(2100L), refined.pauseTimestampsMs)
    }

    @Test
    fun localWhisperJsonParserReconstructsWordsFiltersHallucinationsAndTagsProvenance() {
        val sampleJson = """
            {
              "ok": true,
              "detectedLanguage": "tr",
              "segments": [
                {
                  "t0Ms": 120,
                  "t1Ms": 1800,
                  "text": " [BLANK_AUDIO] ",
                  "tokens": []
                },
                {
                  "t0Ms": 2000,
                  "t1Ms": 4500,
                  "text": " Merhaba arkadaşlar bugün klip üretiyoruz.",
                  "tokens": [
                    {"t": " Mer", "s": 2000, "e": 2250},
                    {"t": "haba", "s": 2250, "e": 2500},
                    {"t": " arkadaşlar", "s": 2550, "e": 3100},
                    {"t": " bugün", "s": 3150, "e": 3550},
                    {"t": " klip", "s": 3600, "e": 3950},
                    {"t": " üretiyoruz.", "s": 4000, "e": 4480}
                  ]
                }
              ]
            }
        """.trimIndent()

        val parsed = LocalWhisperJsonParser.parseTranscriptionJson(
            jsonRaw = sampleJson,
            timeOffsetMs = 10_000L,
            sourceFingerprint = "fp_turkish_video"
        )
        assertTrue(parsed.ok)
        assertEquals("tr", parsed.detectedLanguage)
        assertEquals(1, parsed.cues.size)
        val cue = parsed.cues.single()
        assertEquals("Merhaba arkadaşlar bugün klip üretiyoruz.", cue.text)
        assertEquals(12_000L, cue.startMs)
        assertEquals(14_500L, cue.endMs)
        assertEquals("fp_turkish_video", cue.sourceFingerprint)
        assertTrue(cue.hasRealWordTimestamps)
        assertEquals(listOf("Merhaba", "arkadaşlar", "bugün", "klip", "üretiyoruz."), cue.words.map { it.text })
        assertEquals(12_000L, cue.words.first().startMs)
        assertEquals(12_500L, cue.words.first().endMs)

        // PCM float normalization check
        val floats = LocalWhisperEngine.pcm16ToFloatArray(shortArrayOf(0, 16384, -32768))
        assertEquals(0f, floats[0], 0.001f)
        assertEquals(0.5f, floats[1], 0.001f)
        assertEquals(-1.0f, floats[2], 0.001f)
    }

    @Test
    fun modelCenterCatalogPinsOfficialChecksumsAndTracksSixStateLifecycle() {
        val tempDir = File(System.getProperty("java.io.tmpdir"), "ravnex_m2_cat_${System.nanoTime()}").apply { mkdirs() }
        try {
            val silero = ModelCenterCatalog.entries.first { it.id == "silero_vad_v5_onnx" }
            assertEquals(ModelCenterCatalog.SILERO_VAD_V512_SHA256, silero.expectedSha256)
            assertEquals(ModelLifecycleStage.NOT_INSTALLED, ModelCenterCatalog.resolveLifecycleStage(silero, tempDir))

            val whisperTiny = ModelCenterCatalog.entries.first { it.id == "offline_whisper_asr_status" }
            assertEquals(LocalModelRuntime.DOWNLOADABLE_GGML_JNI, whisperTiny.runtime)
            assertEquals(ModelCenterCatalog.WHISPER_TINY_Q51_SHA256, whisperTiny.expectedSha256)
            assertFalse(whisperTiny.canCoexistWith4kRender)

            val whisperBase = ModelCenterCatalog.entries.first { it.id == "whisper_base_q5_1_ggml" }
            assertEquals(ModelCenterCatalog.WHISPER_BASE_Q51_SHA256, whisperBase.expectedSha256)

            // ML Kit GenAI feature status mapping sanity
            assertEquals(MlKitGenAiFeatureState.UNAVAILABLE, MlKitGenAiEngine.mapFeatureStatus(0))
            assertEquals(MlKitGenAiFeatureState.DOWNLOADABLE, MlKitGenAiEngine.mapFeatureStatus(1))
            assertEquals(MlKitGenAiFeatureState.DOWNLOADING, MlKitGenAiEngine.mapFeatureStatus(2))
            assertEquals(MlKitGenAiFeatureState.AVAILABLE, MlKitGenAiEngine.mapFeatureStatus(3))
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun qwenAndHuggingFaceProvidersEnforceCostTierModalityGatingAndSecretRedaction() {
        assertEquals(CostTier.FREE_TIER, Provider.HUGGINGFACE.costTier)
        assertEquals(CostTier.PAID_API, Provider.QWEN_DASHSCOPE.costTier)
        assertFalse(Provider.HUGGINGFACE.supportsVision)
        assertTrue(Provider.QWEN_DASHSCOPE.supportsVision)
        assertTrue(ModelCatalogParser.inferCapabilities(Provider.QWEN_DASHSCOPE, "qwen-vl-plus").supportsVision)
        assertFalse(ModelCatalogParser.inferCapabilities(Provider.QWEN_DASHSCOPE, "qwen-plus").supportsVision)

        val server = MockWebServer()
        server.start()
        try {
            val baseUrl = server.url("/v1").toString().trimEnd('/')

            // 1. Qwen DashScope MUST be blocked in Free-Only mode (PAID_API) with ZERO network calls!
            val qwenBlocked = AIOrchestrator(
                keyProvider = { if (it == Provider.QWEN_DASHSCOPE) "sk-qwen-test" else null },
                freeOnlyModeProvider = { true },
                paidAllowedProvider = { false },
                baseUrlOverrides = mapOf(Provider.QWEN_DASHSCOPE to baseUrl),
                catalog = ModelCatalog(OkHttpClient()),
                http = OkHttpClient()
            )
            var blocked = false
            try {
                qwenBlocked.complete(Task.SEO, "Test")
            } catch (_: AllProvidersFailedException) {
                blocked = true
            }
            assertTrue("PAID_API Qwen must be blocked in Free-Only mode", blocked)
            assertEquals(0, server.requestCount)

            // 2. Hugging Face text-only provider MUST NEVER be called for Task.VISION!
            val hfVisionOrch = AIOrchestrator(
                keyProvider = { if (it == Provider.HUGGINGFACE) "hf_test_token" else null },
                freeOnlyModeProvider = { true },
                baseUrlOverrides = mapOf(Provider.HUGGINGFACE to baseUrl),
                catalog = ModelCatalog(OkHttpClient()),
                http = OkHttpClient()
            )
            var visionRejected = false
            try {
                hfVisionOrch.complete(Task.VISION, "Describe frame", imagesJpegBase64 = listOf("ZmFrZQ=="))
            } catch (_: AllProvidersFailedException) {
                visionRejected = true
            }
            assertTrue("Text-only Hugging Face provider must reject Task.VISION", visionRejected)
            assertEquals("Modality gate must prevent any HTTP call to text-only provider for Vision", 0, server.requestCount)

            // 3. Hugging Face succeeds for Task.SEO AND redacts accidentally embedded API key from outbound prompt!
            server.enqueue(
                MockResponse().setResponseCode(200).setBody(
                    """{"data":[{"id":"Qwen/Qwen2.5-72B-Instruct"},{"id":"meta-llama/Llama-3.3-70B-Instruct"}]}"""
                )
            )
            server.enqueue(
                MockResponse().setResponseCode(200).setBody(
                    """{"choices":[{"message":{"content":"{\"ok\":true,\"title\":\"Temiz Başlık\"}"}}]}"""
                )
            )
            AiHubRouter.clearTelemetry()
            val res = hfVisionOrch.complete(
                Task.SEO,
                "Generate title; leaked test token gsk_secret_1234567890abcdef should never leave phone"
            )
            assertEquals(Provider.HUGGINGFACE, res.provider)
            assertEquals("Qwen/Qwen2.5-72B-Instruct", res.model)
            val modelsReq = server.takeRequest()
            assertTrue(modelsReq.path!!.endsWith("/models"))
            val chatReq = server.takeRequest()
            val sentBody = chatReq.body.readUtf8()
            assertFalse("Outbound prompt must redact secret token!", sentBody.contains("gsk_secret_1234567890abcdef"))
            assertTrue("AI Hub telemetry must record executed Hugging Face call", AiHubRouter.recentTelemetry().any { it.providerId == "huggingface" && it.success })
        } finally {
            server.shutdown()
        }
    }
}
