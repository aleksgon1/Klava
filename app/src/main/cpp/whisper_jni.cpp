#include "common.hpp"
#include "whisper.h"
#include <cmath>

namespace {
using Model = std::unique_ptr<whisper_context, decltype(&whisper_free)>;
using State = std::unique_ptr<whisper_state, decltype(&whisper_free_state)>;
Model model(nullptr, whisper_free);
std::string loaded;
}

extern "C" JNIEXPORT void JNICALL
Java_ru_lad_ime_Native_wCancel(JNIEnv *, jobject, jlong next) {
    lad::cancel(next);
}

extern "C" JNIEXPORT void JNICALL
Java_ru_lad_ime_Native_wFree(JNIEnv *, jobject) {
    model.reset();
    loaded.clear();
}

extern "C" JNIEXPORT jbyteArray JNICALL
Java_ru_lad_ime_Native_wRun(JNIEnv * env, jobject, jstring file, jfloatArray input,
                            jstring language, jlong id) try {
    if (lad::cancelled(&id)) return nullptr;
    const auto n = env->GetArrayLength(input);
    if (n < 1600 || n > 17 * WHISPER_SAMPLE_RATE) return nullptr;
    lad::Scratch<float> audio(n);
    env->GetFloatArrayRegion(input, 0, n, audio.data());
    if (env->ExceptionCheck()) return nullptr;
    float peak = 0;
    for (float sample : audio.values) {
        if (!std::isfinite(sample)) return nullptr;
        peak = std::max(peak, std::fabs(sample));
    }
    // The caller does speech segmentation. Guard against digital silence here too.
    if (peak < 0.001f) return nullptr;
    const auto path = lad::identifier(env, file);
    if (path.empty()) return nullptr;
    const auto lang = lad::identifier(env, language);
    if (lang != "ru" && lang != "en" && lang != "auto") return nullptr;
    if (!model || loaded != path) {
        model.reset();
        whisper_log_set(lad::quiet, nullptr);
        ggml_log_set(lad::quiet, nullptr);
        auto cp = whisper_context_default_params();
        cp.use_gpu = false;
        model.reset(whisper_init_from_file_with_params_no_state(path.c_str(), cp));
        if (!model || !whisper_is_multilingual(model.get())) {
            model.reset();
            return nullptr;
        }
        loaded = path;
    }
    if (lad::cancelled(&id)) return nullptr;
    // Retain model weights only. Mel data, KV cache and hypotheses belong to one call.
    State state(whisper_init_state(model.get()), whisper_free_state);
    if (!state || lad::cancelled(&id)) return nullptr;
    auto p = whisper_full_default_params(WHISPER_SAMPLING_GREEDY);
    p.n_threads = 4;
    p.language = lang.c_str();
    p.translate = false;
    p.detect_language = false; // "auto" detects and continues, rather than returning just the language.
    p.no_context = true;
    p.no_timestamps = true;
    p.single_segment = true;
    p.print_progress = p.print_realtime = p.print_timestamps = p.print_special = false;
    p.suppress_nst = false;
    p.temperature = p.temperature_inc = 0.0f;
    p.greedy.best_of = 1;
    p.abort_callback = lad::cancelled;
    p.abort_callback_user_data = &id;
    // 50 encoder frames per second. A little padding avoids clipping word endings.
    p.audio_ctx = std::min(whisper_n_audio_ctx(model.get()), ((n + 319) / 320 + 100 + 31) & ~31);
    const auto status = whisper_full_with_state(model.get(), state.get(), p, audio.data(), n);
    // v1.7.6 releases state internally if resizing the decoder cache fails.
    if (status == -7) state.release();
    if (status != 0 || lad::cancelled(&id)) return nullptr;
    std::string text;
    const int count = whisper_full_n_segments_from_state(state.get());
    for (int i = 0; i < count; ++i) {
        if (whisper_full_get_segment_no_speech_prob_from_state(state.get(), i) >= 0.65f) continue;
        const char * s = whisper_full_get_segment_text_from_state(state.get(), i);
        if (s) text += s;
    }
    return lad::output(env, text, id);
} catch (...) {
    model.reset();
    return nullptr;
}
