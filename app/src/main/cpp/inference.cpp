#include <jni.h>
#include <llama.h>
#include <sys/stat.h>
#include <sched.h>
#include <algorithm>
#include <chrono>
#include <cstdint>
#include <memory>
#include <mutex>
#include <string>
#include <vector>

namespace {
using ModelPtr = std::unique_ptr<llama_model, decltype(&llama_model_free)>;

struct FileStamp {
    dev_t dev = 0;
    ino_t ino = 0;
    off_t size = 0;
    int64_t mtime_sec = 0;
    int64_t mtime_nsec = 0;
    int64_t ctime_sec = 0;
    int64_t ctime_nsec = 0;

    bool operator==(const FileStamp &other) const {
        return dev == other.dev &&
               ino == other.ino &&
               size == other.size &&
               mtime_sec == other.mtime_sec &&
               mtime_nsec == other.mtime_nsec &&
               ctime_sec == other.ctime_sec &&
               ctime_nsec == other.ctime_nsec;
    }
};

bool read_file_stamp(const std::string &path, FileStamp &out) {
    struct stat st {};
    if (stat(path.c_str(), &st) != 0 || !S_ISREG(st.st_mode)) return false;
    out.dev = st.st_dev;
    out.ino = st.st_ino;
    out.size = st.st_size;
    out.mtime_sec = static_cast<int64_t>(st.st_mtim.tv_sec);
    out.mtime_nsec = static_cast<int64_t>(st.st_mtim.tv_nsec);
    out.ctime_sec = static_cast<int64_t>(st.st_ctim.tv_sec);
    out.ctime_nsec = static_cast<int64_t>(st.st_ctim.tv_nsec);
    return true;
}

struct LoadedModel {
    ModelPtr model{nullptr, llama_model_free};
    std::string path;
    FileStamp stamp{};

    void clear() {
        model.reset();
        path.clear();
        stamp = {};
    }
};

std::mutex model_lock;
LoadedModel cached_model;
constexpr int context_size = 2048;
constexpr int output_limit = 192;

std::string bytes(JNIEnv *env, jbyteArray input) {
    std::string data(env->GetArrayLength(input), '\0');
    env->GetByteArrayRegion(input, 0, data.size(), reinterpret_cast<jbyte *>(data.data()));
    return data;
}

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
    MODEL_REUSED = 10,
    MODEL_RESIDENT = 11,
    METRIC_COUNT = 12,
};

#ifndef NDEBUG
using Clock = std::chrono::steady_clock;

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
    void set(Metric, jlong) {}
    void mark_cancelled() {}
    void mark_completed() {}
};
#endif
}

extern "C" JNIEXPORT void JNICALL
Java_app_loomix_NativeCpu_release(JNIEnv *, jobject) {
    std::lock_guard<std::mutex> lock(model_lock);
    cached_model.clear();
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
        timing.set(MODEL_RESIDENT, cached_model.model ? 1 : 0);
        return nullptr;
    }
    try {
        const std::string model_path = bytes(env, path);
        FileStamp stamp{};
        if (!read_file_stamp(model_path, stamp)) {
            cached_model.clear();
            timing.set(MODEL_REUSED, 0);
            timing.set(MODEL_RESIDENT, 0);
            return nullptr;
        }

        static std::once_flag init;
        std::call_once(init, [] {
            llama_log_set([](ggml_log_level, const char *, void *) {}, nullptr);
            llama_backend_init();
        });

        const bool cache_hit = cached_model.model &&
                               cached_model.path == model_path &&
                               cached_model.stamp == stamp;
        if (cache_hit) {
            timing.set(MODEL_REUSED, 1);
        } else {
            // Release any previously resident weights before loading a new model.
            cached_model.clear();
            auto model_params = llama_model_default_params();
            model_params.n_gpu_layers = 0;
#ifndef NDEBUG
            const auto load_start = Clock::now();
#endif
            ModelPtr loaded(llama_model_load_from_file(model_path.c_str(), model_params),
                            llama_model_free);
#ifndef NDEBUG
            timing.set(LOAD_NS, elapsed_ns(load_start, Clock::now()));
#endif
            timing.set(MODEL_REUSED, 0);
            if (!loaded) {
                timing.set(MODEL_RESIDENT, 0);
                return nullptr;
            }
            FileStamp after_stamp{};
            if (!read_file_stamp(model_path, after_stamp) || !(after_stamp == stamp)) {
                timing.set(MODEL_RESIDENT, 0);
                return nullptr;
            }
            cached_model.model = std::move(loaded);
            cached_model.path = model_path;
            cached_model.stamp = stamp;
        }
        timing.set(MODEL_RESIDENT, cached_model.model ? 1 : 0);
        if (cancelled()) {
            timing.mark_cancelled();
            return nullptr;
        }

        llama_model *model = cached_model.model.get();
        auto vocab = llama_model_get_vocab(model);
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
        // Respect Android's process affinity, including restricted CPU sets.
        cpu_set_t available{};
        const bool wide = sched_getaffinity(0, sizeof(available), &available) == 0 &&
                          CPU_COUNT(&available) >= 8;
        params.n_threads_batch = wide ? 4 : 2;
#ifndef NDEBUG
        const auto context_start = Clock::now();
#endif
        std::unique_ptr<llama_context, decltype(&llama_free)> ctx(
            llama_init_from_model(model, params), llama_free);
#ifndef NDEBUG
        timing.set(CONTEXT_INIT_NS, elapsed_ns(context_start, Clock::now()));
#endif
        // The context holds references to the weights until llama_free returns.
        const auto discard = [&] {
            ctx.reset();
            cached_model.clear();
            timing.set(MODEL_RESIDENT, 0);
        };
        if (!ctx) {
            discard();
            return nullptr;
        }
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
                discard();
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
                discard();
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
                if (!chunk) {
                    discard();
                    return nullptr;
                }
                env->SetByteArrayRegion(chunk, 0, length, reinterpret_cast<const jbyte *>(piece));
                if (!env->ExceptionCheck()) env->CallVoidMethod(sink, accept, chunk);
                env->DeleteLocalRef(chunk);
                if (env->ExceptionCheck()) {
                    discard();
                    return nullptr;
                }
            }
            if (llama_decode(ctx.get(), llama_batch_get_one(&token, 1))) {
#ifndef NDEBUG
                timing.set(GENERATED_TOKENS, generated);
#endif
                discard();
                return nullptr;
            }
        }
#ifndef NDEBUG
        timing.set(GENERATED_TOKENS, generated);
#endif
        auto reply = env->NewByteArray(output.size());
        if (!reply) {
            discard();
            return nullptr;
        }
        env->SetByteArrayRegion(reply, 0, output.size(),
                                reinterpret_cast<const jbyte *>(output.data()));
        timing.mark_completed();
        return reply;
    } catch (const std::exception &) {
        cached_model.clear();
        timing.set(MODEL_RESIDENT, 0);
        return nullptr;
    }
}
