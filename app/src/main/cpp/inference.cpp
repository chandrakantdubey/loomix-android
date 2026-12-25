#include <jni.h>
#include <llama.h>
#include <algorithm>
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
}

extern "C" JNIEXPORT jbyteArray JNICALL
Java_app_loomix_NativeCpu_generate(JNIEnv *env, jobject, jbyteArray path,
                                   jbyteArray input, jobject cancellation) {
    const auto get = env->GetMethodID(env->GetObjectClass(cancellation), "get", "()Z");
    const auto cancelled = [&] { return env->CallBooleanMethod(cancellation, get); };
    std::lock_guard<std::mutex> lock(model_lock);
    if (cancelled()) return nullptr;
    try {
        static std::once_flag init;
        std::call_once(init, [] {
            llama_log_set([](ggml_log_level, const char *, void *) {}, nullptr);
            llama_backend_init();
        });
        auto model_params = llama_model_default_params();
        model_params.n_gpu_layers = 0;
        std::unique_ptr<llama_model, decltype(&llama_model_free)> model(
            llama_model_load_from_file(bytes(env, path).c_str(), model_params), llama_model_free);
        if (!model || cancelled()) return nullptr;

        auto vocab = llama_model_get_vocab(model.get());
        auto prompt = bytes(env, input);
        std::vector<llama_token> tokens(context_size - output_limit);
        const auto count = llama_tokenize(vocab, prompt.data(), prompt.size(),
                                           tokens.data(), tokens.size(), false, true);
        if (count <= 0) return env->NewByteArray(0);

        auto params = llama_context_default_params();
        params.n_ctx = context_size;
        params.n_batch = 128;
        params.n_ubatch = 128;
        params.n_threads = params.n_threads_batch = 4;
        std::unique_ptr<llama_context, decltype(&llama_free)> ctx(
            llama_init_from_model(model.get(), params), llama_free);
        if (!ctx) return nullptr;
        for (int start = 0; start < count; start += 128) {
            auto batch = llama_batch_get_one(tokens.data() + start, std::min(128, count - start));
            if (cancelled() || llama_decode(ctx.get(), batch)) return nullptr;
        }
        std::unique_ptr<llama_sampler, decltype(&llama_sampler_free)> sampler(
            llama_sampler_init_greedy(), llama_sampler_free);
        std::string output;
        for (int step = 0; step < output_limit && !cancelled(); ++step) {
            auto token = llama_sampler_sample(sampler.get(), ctx.get(), -1);
            if (llama_vocab_is_eog(vocab, token)) break;
            char piece[1024];
            int length = llama_token_to_piece(vocab, token, piece, sizeof(piece), 0, false);
            if (length < 0) return nullptr;
            output.append(piece, length);
            if (llama_decode(ctx.get(), llama_batch_get_one(&token, 1))) return nullptr;
        }
        auto reply = env->NewByteArray(output.size());
        if (reply) env->SetByteArrayRegion(reply, 0, output.size(),
                                           reinterpret_cast<const jbyte *>(output.data()));
        return reply;
    } catch (const std::exception &) {
        return nullptr;
    }
}
