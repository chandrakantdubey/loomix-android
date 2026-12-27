#include <jni.h>
#include <llama.h>
#include <algorithm>
#include <chrono>
#include <memory>
#include <mutex>
#include <string>
#include <vector>

namespace {
std::mutex model_lock;
constexpr int context_size = 2048;
constexpr int output_limit = 192;

std::string bytes(JNIEnv *env, jbyteArray input) {
    std::string data(env->GetArrayLength(input), '\0');
    env->GetByteArrayRegion(input, 0, data.size(), reinterpret_cast<jbyte *>(data.data()));
    return data;
}

#ifndef NDEBUG
using Clock = std::chrono::steady_clock;

enum Metric : jsize {
    LOAD_NS = 0,
    TOKENIZE_NS = 1,
    CONTEXT_INIT_NS = 2,
    PROMPT_EVAL_NS = 3,
    FIRST_TOKEN_NS = 4,
    NATIVE_TOTAL_NS = 5,
    PROMPT_TOKENS = 6,
    GENERATED_TOKENS = 7,
    NATIVE_CANCELLED = 8,
    NATIVE_COMPLETED = 9,
    METRIC_COUNT = 10,
};

inline jlong elapsed_ns(Clock::time_point start, Clock::time_point end) {
    const auto delta = std::chrono::duration_cast<std::chrono::nanoseconds>(end - start).count();
    return delta > 0 ? static_cast<jlong>(delta) : 0;
}

struct TimingWriter {
    JNIEnv *env;
    jlongArray target;
    bool enabled;
    Clock::time_point started;
    jlong values[METRIC_COUNT];

    TimingWriter(JNIEnv *env, jlongArray target)
        : env(env),
          target(target),
          enabled(target != nullptr && env->GetArrayLength(target) >= METRIC_COUNT),
          started(Clock::now()) {
        std::fill_n(values, METRIC_COUNT, -1);
        values[NATIVE_CANCELLED] = 0;
        values[NATIVE_COMPLETED] = 0;
    }

    ~TimingWriter() {
        if (!enabled || env->ExceptionCheck()) return;
        values[NATIVE_TOTAL_NS] = elapsed_ns(started, Clock::now());
        env->SetLongArrayRegion(target, 0, METRIC_COUNT, values);
    }

    void set(Metric metric, jlong value) {
        if (enabled) values[metric] = value;
    }

    void mark_cancelled() {
        if (enabled) values[NATIVE_CANCELLED] = 1;
    }

    void mark_completed() {
        if (enabled) values[NATIVE_COMPLETED] = 1;
    }
};
#else
struct TimingWriter {
    TimingWriter(JNIEnv *, jlongArray) {}
    void mark_cancelled() {}
    void mark_completed() {}
};
#endif
}

extern "C" JNIEXPORT jbyteArray JNICALL
Java_app_loomix_NativeCpu_generate(JNIEnv *env, jobject, jbyteArray path,
                                   jbyteArray input, jobject cancellation, jlongArray timings,
                                   jobject sink) {
    const auto accept = sink ? env->GetMethodID(env->GetObjectClass(sink), "accept", "([B)V") : nullptr;
    if (sink && !accept) return nullptr;
    const auto get = env->GetMethodID(env->GetObjectClass(cancellation), "get", "()Z");
    const auto cancelled = [&] { return env->CallBooleanMethod(cancellation, get); };
    std::lock_guard<std::mutex> lock(model_lock);
    TimingWriter timing(env, timings);
    if (cancelled()) {
        timing.mark_cancelled();
        return nullptr;
    }
    try {
        static std::once_flag init;
        std::call_once(init, [] {
            llama_log_set([](ggml_log_level, const char *, void *) {}, nullptr);
            llama_backend_init();
        });
        auto model_params = llama_model_default_params();
        model_params.n_gpu_layers = 0;
#ifndef NDEBUG
        const auto load_start = Clock::now();
#endif
        std::unique_ptr<llama_model, decltype(&llama_model_free)> model(
            llama_model_load_from_file(bytes(env, path).c_str(), model_params), llama_model_free);
#ifndef NDEBUG
        timing.set(LOAD_NS, elapsed_ns(load_start, Clock::now()));
#endif
        if (!model) return nullptr;
        if (cancelled()) {
            timing.mark_cancelled();
            return nullptr;
        }

        auto vocab = llama_model_get_vocab(model.get());
        auto prompt = bytes(env, input);
        std::vector<llama_token> tokens(context_size - output_limit);
#ifndef NDEBUG
        const auto tokenize_start = Clock::now();
#endif
        const auto count = llama_tokenize(vocab, prompt.data(), prompt.size(),
                                           tokens.data(), tokens.size(), false, true);
#ifndef NDEBUG
        timing.set(TOKENIZE_NS, elapsed_ns(tokenize_start, Clock::now()));
        if (count >= 0) timing.set(PROMPT_TOKENS, static_cast<jlong>(count));
#endif
        if (count <= 0) return env->NewByteArray(0);

        auto params = llama_context_default_params();
        params.n_ctx = context_size;
        params.n_batch = 128;
        params.n_ubatch = 128;
        params.n_threads = 4;
        params.n_threads_batch = 2;
#ifndef NDEBUG
        const auto context_start = Clock::now();
#endif
        std::unique_ptr<llama_context, decltype(&llama_free)> ctx(
            llama_init_from_model(model.get(), params), llama_free);
#ifndef NDEBUG
        timing.set(CONTEXT_INIT_NS, elapsed_ns(context_start, Clock::now()));
#endif
        if (!ctx) return nullptr;
#ifndef NDEBUG
        const auto eval_start = Clock::now();
#endif
        for (int start = 0; start < count; start += 128) {
            if (cancelled()) {
#ifndef NDEBUG
                timing.set(PROMPT_EVAL_NS, elapsed_ns(eval_start, Clock::now()));
#endif
                timing.mark_cancelled();
                return nullptr;
            }
            auto batch = llama_batch_get_one(tokens.data() + start, std::min(128, count - start));
            if (llama_decode(ctx.get(), batch)) {
#ifndef NDEBUG
                timing.set(PROMPT_EVAL_NS, elapsed_ns(eval_start, Clock::now()));
#endif
                return nullptr;
            }
        }
#ifndef NDEBUG
        timing.set(PROMPT_EVAL_NS, elapsed_ns(eval_start, Clock::now()));
#endif
        std::unique_ptr<llama_sampler, decltype(&llama_sampler_free)> sampler(
            llama_sampler_init_greedy(), llama_sampler_free);
        std::string output;
        jlong generated = 0;
        for (int step = 0; step < output_limit; ++step) {
            if (cancelled()) {
                timing.mark_cancelled();
#ifndef NDEBUG
                timing.set(GENERATED_TOKENS, generated);
#endif
                return nullptr;
            }
            auto token = llama_sampler_sample(sampler.get(), ctx.get(), -1);
            if (llama_vocab_is_eog(vocab, token)) break;
            char piece[1024];
            int length = llama_token_to_piece(vocab, token, piece, sizeof(piece), 0, false);
            if (length < 0) {
#ifndef NDEBUG
                timing.set(GENERATED_TOKENS, generated);
#endif
                return nullptr;
            }
#ifndef NDEBUG
            if (generated == 0) {
                timing.set(FIRST_TOKEN_NS, elapsed_ns(timing.started, Clock::now()));
            }
#endif
            ++generated;
            output.append(piece, length);
            if (sink && length > 0 && !cancelled()) {
                auto chunk = env->NewByteArray(length);
                if (!chunk) return nullptr;
                env->SetByteArrayRegion(chunk, 0, length, reinterpret_cast<const jbyte *>(piece));
                if (!env->ExceptionCheck()) env->CallVoidMethod(sink, accept, chunk);
                env->DeleteLocalRef(chunk);
                if (env->ExceptionCheck()) return nullptr;
            }
            if (llama_decode(ctx.get(), llama_batch_get_one(&token, 1))) {
#ifndef NDEBUG
                timing.set(GENERATED_TOKENS, generated);
#endif
                return nullptr;
            }
        }
#ifndef NDEBUG
        timing.set(GENERATED_TOKENS, generated);
#endif
        auto reply = env->NewByteArray(output.size());
        if (!reply) return nullptr;
        env->SetByteArrayRegion(reply, 0, output.size(),
                                reinterpret_cast<const jbyte *>(output.data()));
        timing.mark_completed();
        return reply;
    } catch (const std::exception &) {
        return nullptr;
    }
}
