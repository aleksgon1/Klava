#pragma once
#include <jni.h>
#include <algorithm>
#include <atomic>
#include <cstdint>
#include <memory>
#include <string>
#include <vector>
#include "ggml.h"

namespace lad {
// Each DSO has its own copy. Only cancellation is called outside the Kotlin lock.
static std::atomic<jlong> epoch{0};
static void cancel(jlong next) {
    jlong now = epoch.load();
    while (now < next && !epoch.compare_exchange_weak(now, next)) {}
}
static bool cancelled(void * id) {
    return epoch.load() > *static_cast<const jlong *>(id);
}
static void quiet(enum ggml_log_level, const char *, void *) {}

// Only for the app's own model path and language codes. Text travels as UTF-8 bytes.
static std::string identifier(JNIEnv * env, jstring value) {
    const char * chars = env->GetStringUTFChars(value, nullptr);
    if (!chars) return {};
    auto release = [&](const char * p) { env->ReleaseStringUTFChars(value, p); };
    std::unique_ptr<const char, decltype(release)> ref(chars, release);
    return std::string(ref.get());
}

static jbyteArray output(JNIEnv * env, const std::string & text, jlong id) {
    if (cancelled(&id) || text.empty() || text.size() > 65536) return nullptr;
    const auto count = static_cast<jsize>(text.size());
    auto result = env->NewByteArray(count);
    if (result) env->SetByteArrayRegion(result, 0, count, reinterpret_cast<const jbyte *>(text.data()));
    return result;
}

template <typename T> struct Scratch {
    explicit Scratch(size_t length) : values(length) {}
    std::vector<T> values;
    T * data() { return values.data(); }
    ~Scratch() {
        volatile T * p = data();
        for (size_t i = 0; i < values.size(); ++i) p[i] = 0;
    }
};
}
