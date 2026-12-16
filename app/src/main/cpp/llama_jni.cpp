#include "common.hpp"
#include "llama.h"

namespace {
using Model = std::unique_ptr<llama_model, decltype(&llama_model_free)>;
using State = std::unique_ptr<llama_context, decltype(&llama_free)>;
using Sampler = std::unique_ptr<llama_sampler, decltype(&llama_sampler_free)>;
Model model(nullptr, llama_model_free);
std::string loaded;
bool initialized = false;
bool loading(float, void * id) { return !lad::cancelled(id); }
}

extern "C" JNIEXPORT void JNICALL
Java_ru_lad_ime_Native_lCancel(JNIEnv *, jobject, jlong next) {
    lad::cancel(next);
}

extern "C" JNIEXPORT void JNICALL
Java_ru_lad_ime_Native_lFree(JNIEnv *, jobject) {
    model.reset();
    loaded.clear();
}

extern "C" JNIEXPORT jbyteArray JNICALL
Java_ru_lad_ime_Native_lRun(JNIEnv * env, jobject, jstring file, jbyteArray input,
                            jint limit, jlong id) try {
    if (lad::cancelled(&id) || limit < 1 || limit > 1024) return nullptr;
    const auto path = lad::identifier(env, file);
    if (path.empty()) return nullptr;
    const int n = env->GetArrayLength(input);
    if (n <= 0 || n > 32768) return nullptr;
    if (!initialized) {
        llama_log_set(lad::quiet, nullptr);
        ggml_log_set(lad::quiet, nullptr);
        llama_backend_init();
        initialized = true;
    }
    if (!model || loaded != path) {
        model.reset();
        auto mp = llama_model_default_params();
        mp.n_gpu_layers = 0;
        mp.use_mmap = true;
        mp.progress_callback = loading;
        mp.progress_callback_user_data = &id;
        model.reset(llama_model_load_from_file(path.c_str(), mp));
        if (!model) return nullptr;
        loaded = path;
    }
    if (lad::cancelled(&id)) return nullptr;
    auto vocab = llama_model_get_vocab(model.get());
    if (!vocab) return nullptr;
    constexpr int capacity = 3072;
    lad::Scratch<char> prompt(n);
    env->GetByteArrayRegion(input, 0, n, reinterpret_cast<jbyte *>(prompt.data()));
    if (env->ExceptionCheck()) return nullptr;
    lad::Scratch<llama_token> tokens(capacity);
    // The app supplies a complete Qwen3 chat template, without a separate BOS token.
    const int count = llama_tokenize(vocab, prompt.data(), n, tokens.data(), capacity, false, true);
    if (count < 1 || count > capacity - limit) return nullptr;

    auto cp = llama_context_default_params();
    cp.n_ctx = static_cast<uint32_t>((count + limit + 255) & ~255);
    cp.n_batch = cp.n_ubatch = 128;
    cp.n_threads = cp.n_threads_batch = 4;
    cp.abort_callback = lad::cancelled;
    cp.abort_callback_data = &id;
    cp.no_perf = true;
    // Build a fresh cache per request. Do not carry text between editors.
    State state(llama_init_from_model(model.get(), cp), llama_free);
    if (!state || lad::cancelled(&id)) return nullptr;
    for (int i = 0; i < count; i += 128) {
        auto batch = llama_batch_get_one(tokens.data() + i, std::min(128, count - i));
        if (lad::cancelled(&id) || llama_decode(state.get(), batch) != 0) return nullptr;
    }
    Sampler sampler(llama_sampler_init_greedy(), llama_sampler_free);
    if (!sampler) return nullptr;
    std::string text;
    char piece[512];
    for (int i = 0; i < limit && !lad::cancelled(&id); ++i) {
        auto token = llama_sampler_sample(sampler.get(), state.get(), -1);
        if (llama_vocab_is_eog(vocab, token)) return lad::output(env, text, id);
        const int size = llama_token_to_piece(vocab, token, piece, sizeof(piece), 0, false);
        if (size <= 0 || text.size() + size > 16384) return nullptr;
        text.append(piece, size);
        auto batch = llama_batch_get_one(&token, 1);
        if (llama_decode(state.get(), batch) != 0) return nullptr;
    }
    // Never present a partial replacement after a timeout, cancellation or token limit.
    return nullptr;
} catch (...) {
    model.reset();
    return nullptr;
}
