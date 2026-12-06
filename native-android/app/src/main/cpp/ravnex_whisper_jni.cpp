#include <jni.h>
#include <android/log.h>
#include <atomic>
#include <cmath>
#include <cstdint>
#include <cstring>
#include <sstream>
#include <string>
#include <vector>

#include "whisper.h"
#include "ggml.h"

#define TAG "RavnexWhisperJNI"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, TAG, __VA_ARGS__)
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN, TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, TAG, __VA_ARGS__)

namespace {

std::atomic<bool> g_abort_requested{false};

bool ravnex_abort_callback(void * /*user_data*/) {
    return g_abort_requested.load(std::memory_order_relaxed);
}

std::string json_escape(const char *raw) {
    if (!raw) return "";
    std::string out;
    out.reserve(std::strlen(raw) + 16);
    for (const unsigned char *p = reinterpret_cast<const unsigned char *>(raw); *p != '\0'; ++p) {
        const unsigned char c = *p;
        switch (c) {
            case '\"': out += "\\\""; break;
            case '\\': out += "\\\\"; break;
            case '\b': out += "\\b"; break;
            case '\f': out += "\\f"; break;
            case '\n': out += "\\n"; break;
            case '\r': out += "\\r"; break;
            case '\t': out += "\\t"; break;
            default:
                if (c < 0x20) {
                    char buf[8];
                    std::snprintf(buf, sizeof(buf), "\\u%04x", static_cast<unsigned int>(c));
                    out += buf;
                } else {
                    out.push_back(static_cast<char>(c));
                }
                break;
        }
    }
    return out;
}

} // namespace

extern "C" {

JNIEXPORT jstring JNICALL
Java_com_ravnex_clip_modelcenter_LocalWhisperNative_nativeGetSystemInfo(
        JNIEnv *env, jobject /*thiz*/) {
    const char *info = whisper_print_system_info();
    std::string res = "whisper.cpp 1.9.6 | ";
    if (info) res += info;
    return env->NewStringUTF(res.c_str());
}

JNIEXPORT jlong JNICALL
Java_com_ravnex_clip_modelcenter_LocalWhisperNative_nativeInitContext(
        JNIEnv *env, jobject /*thiz*/, jstring model_path_str) {
    if (!model_path_str) return 0L;
    const char *model_path = env->GetStringUTFChars(model_path_str, nullptr);
    if (!model_path) return 0L;

    struct whisper_context_params cparams = whisper_context_default_params();
    cparams.use_gpu = false;
    cparams.flash_attn = false;

    LOGI("Initializing whisper context from: %s", model_path);
    struct whisper_context *ctx = whisper_init_from_file_with_params(model_path, cparams);
    env->ReleaseStringUTFChars(model_path_str, model_path);

    if (!ctx) {
        LOGE("whisper_init_from_file_with_params failed!");
        return 0L;
    }
    return reinterpret_cast<jlong>(ctx);
}

JNIEXPORT void JNICALL
Java_com_ravnex_clip_modelcenter_LocalWhisperNative_nativeFreeContext(
        JNIEnv * /*env*/, jobject /*thiz*/, jlong ctx_ptr) {
    if (ctx_ptr == 0L) return;
    auto *ctx = reinterpret_cast<struct whisper_context *>(ctx_ptr);
    whisper_free(ctx);
    LOGI("Released whisper context cleanly.");
}

JNIEXPORT void JNICALL
Java_com_ravnex_clip_modelcenter_LocalWhisperNative_nativeRequestAbort(
        JNIEnv * /*env*/, jobject /*thiz*/) {
    g_abort_requested.store(true, std::memory_order_relaxed);
}

JNIEXPORT void JNICALL
Java_com_ravnex_clip_modelcenter_LocalWhisperNative_nativeResetAbort(
        JNIEnv * /*env*/, jobject /*thiz*/) {
    g_abort_requested.store(false, std::memory_order_relaxed);
}

JNIEXPORT jstring JNICALL
Java_com_ravnex_clip_modelcenter_LocalWhisperNative_nativeTranscribePcm16k(
        JNIEnv *env,
        jobject /*thiz*/,
        jlong ctx_ptr,
        jfloatArray pcm_float_arr,
        jstring lang_str,
        jint num_threads) {
    if (ctx_ptr == 0L || !pcm_float_arr) {
        return env->NewStringUTF("{\"ok\":false,\"error\":\"invalid_args\",\"segments\":[]}");
    }
    auto *ctx = reinterpret_cast<struct whisper_context *>(ctx_ptr);
    const jsize n_samples = env->GetArrayLength(pcm_float_arr);
    if (n_samples <= 0) {
        return env->NewStringUTF("{\"ok\":false,\"error\":\"empty_audio\",\"segments\":[]}");
    }

    jfloat *samples = env->GetFloatArrayElements(pcm_float_arr, nullptr);
    if (!samples) {
        return env->NewStringUTF("{\"ok\":false,\"error\":\"jni_array_error\",\"segments\":[]}");
    }

    std::string lang;
    if (lang_str) {
        const char *c_lang = env->GetStringUTFChars(lang_str, nullptr);
        if (c_lang) {
            lang = c_lang;
            env->ReleaseStringUTFChars(lang_str, c_lang);
        }
    }

    g_abort_requested.store(false, std::memory_order_relaxed);

    struct whisper_full_params params = whisper_full_default_params(WHISPER_SAMPLING_GREEDY);
    params.print_realtime = false;
    params.print_progress = false;
    params.print_timestamps = false;
    params.print_special = false;
    params.translate = false;
    params.no_context = true;
    params.single_segment = false;
    params.token_timestamps = true;
    params.n_threads = (num_threads > 0 && num_threads <= 8) ? num_threads : 4;
    params.abort_callback = ravnex_abort_callback;
    params.abort_callback_user_data = nullptr;

    if (lang.empty() || lang == "auto") {
        params.language = "auto";
        params.detect_language = false;
    } else {
        params.language = lang.c_str();
    }

    const int rc = whisper_full(ctx, params, samples, static_cast<int>(n_samples));
    env->ReleaseFloatArrayElements(pcm_float_arr, samples, JNI_ABORT);

    if (g_abort_requested.load(std::memory_order_relaxed)) {
        return env->NewStringUTF("{\"ok\":false,\"error\":\"aborted\",\"segments\":[]}");
    }
    if (rc != 0) {
        LOGE("whisper_full failed with rc=%d", rc);
        return env->NewStringUTF("{\"ok\":false,\"error\":\"whisper_full_failed\",\"segments\":[]}");
    }

    const int lang_id = whisper_full_lang_id(ctx);
    const char *detected_lang = (lang_id >= 0) ? whisper_lang_str(lang_id) : "unknown";
    const int n_segments = whisper_full_n_segments(ctx);

    std::ostringstream oss;
    oss << "{\"ok\":true,\"detectedLanguage\":\"" << json_escape(detected_lang) << "\",\"segments\":[";
    bool first_seg = true;
    for (int i = 0; i < n_segments; ++i) {
        const char *text = whisper_full_get_segment_text(ctx, i);
        if (!text || text[0] == '\0') continue;
        // whisper.cpp timestamps are in 10ms ticks (centiseconds) -> convert to ms (* 10)
        const int64_t t0_ms = whisper_full_get_segment_t0(ctx, i) * 10LL;
        const int64_t t1_ms = whisper_full_get_segment_t1(ctx, i) * 10LL;
        if (!first_seg) oss << ",";
        first_seg = false;
        oss << "{\"t0Ms\":" << t0_ms
            << ",\"t1Ms\":" << t1_ms
            << ",\"text\":\"" << json_escape(text) << "\""
            << ",\"tokens\":[";
        const int n_tokens = whisper_full_n_tokens(ctx, i);
        bool first_tok = true;
        for (int k = 0; k < n_tokens; ++k) {
            const whisper_token_data td = whisper_full_get_token_data(ctx, i, k);
            const char *tok_txt = whisper_full_get_token_text(ctx, i, k);
            if (!tok_txt || tok_txt[0] == '\0') continue;
            // Skip whisper special tokens like [_BEG_], [_TT_100]
            if (tok_txt[0] == '[' && tok_txt[1] == '_') continue;
            if (!first_tok) oss << ",";
            first_tok = false;
            oss << "{\"t\":\"" << json_escape(tok_txt)
                << "\",\"s\":" << (td.t0 * 10LL)
                << ",\"e\":" << (td.t1 * 10LL) << "}";
        }
        oss << "]}";
    }
    oss << "]}";

    return env->NewStringUTF(oss.str().c_str());
}

} // extern "C"
