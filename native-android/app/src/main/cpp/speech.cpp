#include <jni.h>
#include <algorithm>
#include <cstdint>
#include <sstream>
#include <string>
#include <vector>
#include "whisper.h"

namespace {
struct Cancellation {
    JavaVM *vm;
    jobject flag;
    jmethodID get;
};

bool cancelled(void *data) {
    auto &state = *static_cast<Cancellation *>(data);
    JNIEnv *env = nullptr;
    bool attached = state.vm->GetEnv(reinterpret_cast<void **>(&env), JNI_VERSION_1_6) == JNI_EDETACHED;
    if (attached && state.vm->AttachCurrentThread(&env, nullptr) != JNI_OK) return true;
    if (!env) return true;
    bool stop = env->CallBooleanMethod(state.flag, state.get);
    if (attached) state.vm->DetachCurrentThread();
    return stop;
}

void quote(std::ostringstream &out, const char *text) {
    out << '"';
    for (; *text; ++text) {
        const unsigned char value = *text;
        if (value == '"' || value == '\\') out << '\\' << *text;
        else if (value >= 32) out << *text;
        else {
            const char *hex = "0123456789abcdef";
            out << "\\u00" << hex[value >> 4] << hex[value & 15];
        }
    }
    out << '"';
}
}

extern "C" JNIEXPORT jlong JNICALL
Java_com_ravnex_clip_OfflineSpeech_open(JNIEnv *env, jclass, jstring model) {
    const char *path = env->GetStringUTFChars(model, nullptr);
    if (!path) return 0;
    auto params = whisper_context_default_params();
    params.use_gpu = false;
    auto *context = whisper_init_from_file_with_params(path, params);
    env->ReleaseStringUTFChars(model, path);
    return reinterpret_cast<jlong>(context);
}

extern "C" JNIEXPORT void JNICALL
Java_com_ravnex_clip_OfflineSpeech_close(JNIEnv *, jclass, jlong handle) {
    if (handle) whisper_free(reinterpret_cast<whisper_context *>(handle));
}

extern "C" JNIEXPORT jbyteArray JNICALL
Java_com_ravnex_clip_OfflineSpeech_infer(JNIEnv *env, jclass, jlong handle, jfloatArray audio,
                                       jint threads, jobject flag) {
    auto *context = reinterpret_cast<whisper_context *>(handle);
    const auto count = env->GetArrayLength(audio);
    std::vector<float> samples(count);
    env->GetFloatArrayRegion(audio, 0, count, samples.data());
    jclass flagType = env->GetObjectClass(flag);
    JavaVM *vm = nullptr;
    if (env->GetJavaVM(&vm) != JNI_OK) return nullptr;
    Cancellation state{vm, env->NewGlobalRef(flag), env->GetMethodID(flagType, "get", "()Z")};
    if (!state.flag || !state.get) return nullptr;
    auto params = whisper_full_default_params(WHISPER_SAMPLING_GREEDY);
    params.language = "tr";
    params.n_threads = threads;
    params.no_context = true;
    params.temperature_inc = 0.0f;
    params.no_speech_thold = 0.5f;
    params.logprob_thold = -0.9f;
    params.token_timestamps = true;
    params.print_progress = false;
    params.print_realtime = false;
    params.print_timestamps = false;
    params.abort_callback = cancelled;
    params.abort_callback_user_data = &state;
    int resultCode = whisper_full(context, params, samples.data(), count);
    env->DeleteGlobalRef(state.flag);
    if (resultCode != 0) return nullptr;

    std::ostringstream out;
    out << '[';
    bool firstSegment = true;
    for (int segment = 0; segment < whisper_full_n_segments(context); ++segment) {
        if (whisper_full_get_segment_no_speech_prob(context, segment) > 0.6f) continue;
        if (!firstSegment) out << ',';
        firstSegment = false;
        out << '[' << whisper_full_get_segment_t0(context, segment) << ','
            << whisper_full_get_segment_t1(context, segment) << ",[";
        bool firstToken = true;
        for (int token = 0; token < whisper_full_n_tokens(context, segment); ++token) {
            auto data = whisper_full_get_token_data(context, segment, token);
            if (data.id >= whisper_token_eot(context)) continue;
            if (!firstToken) out << ',';
            firstToken = false;
            out << '[' << data.t0 << ',' << data.t1 << ',' << data.p << ',';
            // Whisper can split UTF-8 code points across tokens. Preserve the raw bytes.
            const auto *value = reinterpret_cast<const unsigned char *>(
                    whisper_full_get_token_text(context, segment, token));
            std::string encoded;
            const char *hex = "0123456789abcdef";
            for (; *value; ++value) {
                encoded += hex[*value >> 4];
                encoded += hex[*value & 15];
            }
            quote(out, encoded.c_str());
            out << ']';
        }
        out << "]]";
    }
    out << ']';
    const auto json = out.str();
    auto result = env->NewByteArray(static_cast<jsize>(json.size()));
    if (result) env->SetByteArrayRegion(result, 0, static_cast<jsize>(json.size()),
                                      reinterpret_cast<const jbyte *>(json.data()));
    return result;
}
