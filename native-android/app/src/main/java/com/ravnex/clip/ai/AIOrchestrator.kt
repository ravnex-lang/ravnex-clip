package com.ravnex.clip.ai

import android.util.Log
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

data class AIResult(val text: String, val provider: Provider, val model: String)

class AllProvidersFailedException(val errors: List<String>) :
    Exception("Hiçbir AI sağlayıcısı yanıt veremedi:\n" + errors.joinToString("\n"))

/**
 * Walks the provider priority chain for a task. 404/400 -> next model (catalog refreshed);
 * 429/5xx -> next provider; 401/403 -> key invalid, reported to the user and provider skipped.
 * Providers without a stored key are skipped silently.
 */
class AIOrchestrator(
    private val keys: ApiKeyStore,
    private val catalog: ModelCatalog = ModelCatalog(),
    private val http: OkHttpClient = ModelCatalog.defaultClient(),
    private val onStatus: (String) -> Unit = {}
) {
    fun complete(task: Task, prompt: String, imageJpegBase64: String? = null): AIResult {
        val errors = mutableListOf<String>()
        for (p in Provider.priority.getValue(task)) {
            val key = keys.get(p) ?: continue
            val models = try { catalog.chatModels(p, key) } catch (e: ApiException) {
                errors += "${p.displayName}: API anahtarı geçersiz (HTTP ${e.code})"; continue
            }
            modelLoop@ for (model in models.take(4)) {
                onStatus("${p.displayName} · $model deneniyor")
                try {
                    val text = if (p == Provider.GEMINI) gemini(key, model, prompt, imageJpegBase64)
                               else openAiChat(p, key, model, prompt, imageJpegBase64)
                    onStatus("Kullanılan sağlayıcı: ${p.displayName} · $model")
                    return AIResult(text, p, model)
                } catch (e: ApiException) {
                    Log.w(TAG, "task=$task provider=${p.id} model=$model", e)
                    when (e.code) {
                        400, 404 -> { catalog.invalidate(p); errors += "${p.displayName}/$model: model yok (HTTP ${e.code})"; continue@modelLoop }
                        401, 403 -> { errors += "${p.displayName}: API anahtarı hatalı veya yetkisiz (HTTP ${e.code})"; break@modelLoop }
                        429 -> { errors += "${p.displayName}: kota/rate limit (HTTP 429)"; break@modelLoop }
                        else -> { errors += "${p.displayName}: servis hatası (HTTP ${e.code})"; break@modelLoop }
                    }
                } catch (e: Exception) {
                    Log.e(TAG, "task=$task provider=${p.id} model=$model", e)
                    errors += "${p.displayName}: ${e.javaClass.simpleName}: ${e.message}"; break@modelLoop
                }
            }
        }
        if (errors.isEmpty()) errors += "Bu görev için API anahtarı girilmiş sağlayıcı yok (Hesaplar ekranından ekleyin)."
        throw AllProvidersFailedException(errors)
    }

    /** Transcription: Groq Whisper -> OpenAI Whisper. Returns verbose_json text with segment timings. */
    fun transcribe(audio: File, language: String = "tr"): AIResult {
        val errors = mutableListOf<String>()
        for (p in Provider.priority.getValue(Task.TRANSCRIPTION)) {
            val key = keys.get(p) ?: continue
            val models = runCatching { catalog.whisperModels(p, key) }.getOrDefault(p.whisperFallbacks)
            for (model in models) {
                onStatus("Transkripsiyon: ${p.displayName} · $model")
                val body = MultipartBody.Builder().setType(MultipartBody.FORM)
                    .addFormDataPart("model", model).addFormDataPart("language", language)
                    .addFormDataPart("response_format", "verbose_json")
                    .addFormDataPart("file", audio.name, audio.asRequestBody("audio/mp4".toMediaType())).build()
                try {
                    return AIResult(post(p, "${p.baseUrl}/audio/transcriptions", key, body), p, model)
                } catch (e: ApiException) {
                    errors += e.message.orEmpty().take(200)
                    if (e.code != 404 && e.code != 400) break
                }
            }
        }
        throw AllProvidersFailedException(errors.ifEmpty { listOf("Groq veya OpenAI API anahtarı gerekli.") })
    }

    /** Connection test used by the Accounts screen: lists live models (proves the key works). */
    fun test(p: Provider, key: String): List<String> { catalog.invalidate(p); return catalog.chatModels(p, key) }

    private fun gemini(key: String, model: String, prompt: String, image: String?): String {
        val parts = JSONArray().put(JSONObject().put("text", prompt))
        if (image != null) parts.put(JSONObject().put("inline_data", JSONObject().put("mime_type", "image/jpeg").put("data", image)))
        val req = JSONObject().put("contents", JSONArray().put(JSONObject().put("parts", parts)))
        val raw = post(Provider.GEMINI, "${Provider.GEMINI.baseUrl}/models/$model:generateContent?key=$key", null,
            req.toString().toRequestBody(JSON))
        return JSONObject(raw).getJSONArray("candidates").getJSONObject(0)
            .getJSONObject("content").getJSONArray("parts").getJSONObject(0).getString("text")
    }

    private fun openAiChat(p: Provider, key: String, model: String, prompt: String, image: String?): String {
        val content: Any = if (image == null) prompt else JSONArray()
            .put(JSONObject().put("type", "text").put("text", prompt))
            .put(JSONObject().put("type", "image_url").put("image_url", JSONObject().put("url", "data:image/jpeg;base64,$image")))
        val req = JSONObject().put("model", model)
            .put("messages", JSONArray().put(JSONObject().put("role", "user").put("content", content)))
        val raw = post(p, "${p.baseUrl}/chat/completions", key, req.toString().toRequestBody(JSON))
        return JSONObject(raw).getJSONArray("choices").getJSONObject(0).getJSONObject("message").getString("content")
    }

    private fun post(p: Provider, url: String, key: String?, body: okhttp3.RequestBody): String {
        val b = Request.Builder().url(url).post(body)
        if (key != null) b.header("Authorization", "Bearer $key")
        http.newCall(b.build()).execute().use { r ->
            val text = r.body?.string().orEmpty()
            if (!r.isSuccessful) throw ApiException(p, r.code, text.take(300))
            return text
        }
    }

    companion object {
        private const val TAG = "RavnexAI"
        private val JSON = "application/json; charset=utf-8".toMediaType()
    }
}
