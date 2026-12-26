#include <jni.h>

#include "chat.h"
#include "ggml-backend.h"
#include "llama.h"
#include "mtmd-helper.h"
#include "mtmd.h"

#include <algorithm>
#include <atomic>
#include <cstdint>
#include <cstdio>
#include <fstream>
#include <memory>
#include <mutex>
#include <stdexcept>
#include <string>
#include <vector>

namespace {

std::mutex engine_mutex;
std::mutex request_mutex;
bool gpu_loaded = false;
llama_model * model = nullptr;
llama_context * context = nullptr;
mtmd_context * vision_context = nullptr;
common_chat_templates_ptr chat_templates;
bool backend_initialized = false;
std::atomic<int64_t> active_request{0};
std::atomic<bool> cancelled{false};

bool should_abort(void *) {
    return cancelled.load();
}

// Lets Stop interrupt the image encoder between parts of its graph. The partial result is
// thrown away by the cancellation check that follows.
bool vision_checkpoint(ggml_tensor *, bool ask, void *) {
    static std::atomic<uint32_t> nodes{0};
    if (ask) {
        // Returning false only ends the current part (one per backend), so once stopped, check
        // after every node and the later parts give up after their first one.
        return cancelled.load() || nodes++ % 64 == 0;
    }
    return !cancelled.load();
}

bool continue_loading(float, void *) {
    return !cancelled.load();
}

void check_cancelled() {
    if (cancelled.load()) {
        throw std::runtime_error("Analysis stopped");
    }
}

// State after the fixed system turn. The hybrid model cannot rewind its recurrent memory,
// so this is saved once and restored for every following request, and kept on disk so that the
// next task does not read the same instructions again. It holds no user data.
std::string cached_system_turn;
std::vector<uint8_t> cached_state;
llama_pos cached_positions = 0;
std::string state_prefix;

std::string state_file(const std::string & system_turn) {
    uint64_t hash = 14695981039346656037ull;
    for (const char c : system_turn) {
        hash = (hash ^ static_cast<unsigned char>(c)) * 1099511628211ull;
    }
    return state_prefix + std::to_string(hash) + ".state";
}

bool read_state(const std::string & path, std::vector<uint8_t> & state, llama_pos & positions) {
    std::ifstream file(path, std::ios::binary);
    llama_pos stored = 0;
    uint64_t size = 0;
    if (!file.read(reinterpret_cast<char *>(&stored), sizeof(stored)) ||
        !file.read(reinterpret_cast<char *>(&size), sizeof(size)) || size == 0 || size > (1ull << 30)) {
        return false;
    }
    state.resize(size);
    if (!file.read(reinterpret_cast<char *>(state.data()), static_cast<std::streamsize>(size))) {
        return false;
    }
    positions = stored;
    return true;
}

void write_state(const std::string & path, const std::vector<uint8_t> & state, llama_pos positions) {
    const std::string partial = path + ".part";
    const uint64_t size = state.size();
    std::ofstream file(partial, std::ios::binary | std::ios::trunc);
    file.write(reinterpret_cast<const char *>(&positions), sizeof(positions));
    file.write(reinterpret_cast<const char *>(&size), sizeof(size));
    file.write(reinterpret_cast<const char *>(state.data()), static_cast<std::streamsize>(size));
    file.close();
    if (!file || std::rename(partial.c_str(), path.c_str()) != 0) {
        std::remove(partial.c_str());
    }
}

void release_model() {
    cached_system_turn.clear();
    cached_state.clear();
    chat_templates.reset();
    if (vision_context) {
        mtmd_free(vision_context);
        vision_context = nullptr;
    }
    if (context) {
        llama_free(context);
        context = nullptr;
    }
    if (model) {
        llama_model_free(model);
        model = nullptr;
    }
}

std::string from_java(JNIEnv * env, jstring value) {
    if (value == nullptr) {
        return {};
    }
    const jchar * chars = env->GetStringChars(value, nullptr);
    if (chars == nullptr) {
        throw std::runtime_error("Could not read the inference input");
    }
    const jsize length = env->GetStringLength(value);
    std::string result;
    for (jsize i = 0; i < length; ++i) {
        uint32_t codepoint = chars[i];
        if (codepoint >= 0xd800 && codepoint <= 0xdbff &&
            i + 1 < length && chars[i + 1] >= 0xdc00 && chars[i + 1] <= 0xdfff
        ) {
            codepoint = 0x10000 + ((codepoint - 0xd800) << 10) +
                (chars[++i] - 0xdc00);
        } else if (codepoint >= 0xd800 && codepoint <= 0xdfff) {
            codepoint = 0xfffd;
        }
        if (codepoint < 0x80) {
            result.push_back(static_cast<char>(codepoint));
        } else if (codepoint < 0x800) {
            result.push_back(static_cast<char>(0xc0 | (codepoint >> 6)));
            result.push_back(static_cast<char>(0x80 | (codepoint & 0x3f)));
        } else if (codepoint < 0x10000) {
            result.push_back(static_cast<char>(0xe0 | (codepoint >> 12)));
            result.push_back(static_cast<char>(0x80 | ((codepoint >> 6) & 0x3f)));
            result.push_back(static_cast<char>(0x80 | (codepoint & 0x3f)));
        } else {
            result.push_back(static_cast<char>(0xf0 | (codepoint >> 18)));
            result.push_back(static_cast<char>(0x80 | ((codepoint >> 12) & 0x3f)));
            result.push_back(static_cast<char>(0x80 | ((codepoint >> 6) & 0x3f)));
            result.push_back(static_cast<char>(0x80 | (codepoint & 0x3f)));
        }
    }
    env->ReleaseStringChars(value, chars);
    return result;
}

void throw_java(JNIEnv * env, const std::string & message) {
    jclass exception_class = env->FindClass("java/lang/IllegalStateException");
    if (exception_class) {
        env->ThrowNew(exception_class, message.c_str());
    }
}

jstring to_java(JNIEnv * env, const std::string & value) {
    std::vector<jchar> utf16;
    for (size_t i = 0; i < value.size();) {
        const auto first = static_cast<unsigned char>(value[i]);
        uint32_t codepoint = 0xfffd;
        size_t length = 1;
        if (first < 0x80) {
            codepoint = first;
        } else if ((first & 0xe0) == 0xc0 && i + 1 < value.size()) {
            codepoint = static_cast<uint32_t>(first & 0x1f) << 6;
            codepoint |= static_cast<unsigned char>(value[i + 1]) & 0x3f;
            length = 2;
        } else if ((first & 0xf0) == 0xe0 && i + 2 < value.size()) {
            codepoint = static_cast<uint32_t>(first & 0x0f) << 12;
            codepoint |= static_cast<uint32_t>(
                static_cast<unsigned char>(value[i + 1]) & 0x3f
            ) << 6;
            codepoint |= static_cast<unsigned char>(value[i + 2]) & 0x3f;
            length = 3;
        } else if ((first & 0xf8) == 0xf0 && i + 3 < value.size()) {
            codepoint = static_cast<uint32_t>(first & 0x07) << 18;
            codepoint |= static_cast<uint32_t>(
                static_cast<unsigned char>(value[i + 1]) & 0x3f
            ) << 12;
            codepoint |= static_cast<uint32_t>(
                static_cast<unsigned char>(value[i + 2]) & 0x3f
            ) << 6;
            codepoint |= static_cast<unsigned char>(value[i + 3]) & 0x3f;
            length = 4;
        }
        if (codepoint > 0x10ffff || (codepoint >= 0xd800 && codepoint <= 0xdfff)) {
            codepoint = 0xfffd;
            length = 1;
        }
        if (codepoint <= 0xffff) {
            utf16.push_back(static_cast<jchar>(codepoint));
        } else {
            codepoint -= 0x10000;
            utf16.push_back(static_cast<jchar>(0xd800 + (codepoint >> 10)));
            utf16.push_back(static_cast<jchar>(0xdc00 + (codepoint & 0x3ff)));
        }
        i += length;
    }
    return env->NewString(utf16.data(), static_cast<jsize>(utf16.size()));
}

// Tasks, history and screen labels are untrusted: keep them from forming chat control tokens
// or extra image markers.
std::string neutralize_markers(std::string text) {
    for (const char * marker : {"<|", "<__"}) {
        for (size_t at = text.find(marker); at != std::string::npos; at = text.find(marker, at + 2)) {
            text.insert(at + 1, " ");
        }
    }
    return text;
}

std::string format_prompt(const std::string & system_text, const std::string & user_text, bool thinking) {
    // Sico rejects a system-only history, even as an intermediate render.
    common_chat_templates_inputs inputs;
    inputs.add_generation_prompt = true;
    inputs.enable_thinking = thinking;
    auto & system = inputs.messages.emplace_back();
    system.role = "system";
    system.content = system_text;
    auto & user = inputs.messages.emplace_back();
    user.role = "user";
    user.content = user_text;
    return common_chat_templates_apply(chat_templates.get(), inputs).prompt.str();
}

// Reports progress to the app's SicoProgress listener, if there is one.
class Progress {
public:
    Progress(JNIEnv * env, jobject listener) : env(env), listener(listener) {
        if (!listener) {
            return;
        }
        jclass type = env->GetObjectClass(listener);
        image_read = env->GetMethodID(type, "onImageRead", "(JI)V");
        reply = env->GetMethodID(type, "onReply", "(Ljava/lang/String;)V");
        finished = env->GetMethodID(type, "onFinished", "(JJI)V");
        check();
    }

    void on_image_read(int64_t millis, size_t tokens) {
        image_millis_total += millis;
        if (listener) {
            env->CallVoidMethod(listener, image_read, static_cast<jlong>(millis), static_cast<jint>(tokens));
            check();
        }
    }

    int64_t image_millis() const {
        return image_millis_total;
    }

    void on_reply(const std::string & text) {
        if (listener) {
            jstring value = to_java(env, text);
            env->CallVoidMethod(listener, reply, value);
            env->DeleteLocalRef(value);
            check();
        }
    }

    void on_finished(int64_t prompt_millis, int64_t reply_millis, int tokens) {
        if (listener) {
            env->CallVoidMethod(
                listener, finished,
                static_cast<jlong>(prompt_millis), static_cast<jlong>(reply_millis), static_cast<jint>(tokens)
            );
            check();
        }
    }

private:
    void check() {
        if (env->ExceptionCheck()) {
            env->ExceptionClear();
            throw std::runtime_error("Could not report Sico progress");
        }
    }

    JNIEnv * env;
    jobject listener;
    jmethodID image_read = nullptr;
    jmethodID reply = nullptr;
    jmethodID finished = nullptr;
    int64_t image_millis_total = 0;
};

llama_pos evaluate(
    const std::string & text,
    const mtmd_bitmap * bitmap,
    llama_pos n_past,
    bool logits_last,
    Progress * progress
) {
    std::unique_ptr<mtmd_input_chunks, decltype(&mtmd_input_chunks_free)> chunks(
        mtmd_input_chunks_init(),
        mtmd_input_chunks_free
    );
    if (!chunks) {
        throw std::runtime_error("Could not allocate Sico input buffers");
    }
    mtmd_input_text input_text{text.data(), text.size(), n_past == 0, true};
    const mtmd_bitmap * bitmaps[] = {bitmap};
    if (mtmd_tokenize(vision_context, chunks.get(), &input_text, bitmaps, bitmap ? 1 : 0) != 0) {
        throw std::runtime_error("Could not prepare the screenshot for Sico inference");
    }
    const size_t count = mtmd_input_chunks_size(chunks.get());
    for (size_t i = 0; i < count; ++i) {
        check_cancelled();
        const mtmd_input_chunk * chunk = mtmd_input_chunks_get(chunks.get(), i);
        int failed = 0;
        if (mtmd_input_chunk_get_type(chunk) == MTMD_INPUT_CHUNK_TYPE_IMAGE) {
            const int64_t started = ggml_time_ms();
            mtmd::batch_ptr batch(mtmd_batch_init(vision_context));
            failed = mtmd_batch_add_chunk(batch.get(), chunk);
            if (!failed) {
                failed = mtmd_batch_encode(batch.get());
            }
            check_cancelled();
            if (!failed) {
                if (progress) {
                    progress->on_image_read(ggml_time_ms() - started, mtmd_input_chunk_get_n_tokens(chunk));
                }
                failed = mtmd_helper_decode_batch_chunk(
                    vision_context, context, chunk, batch.get(), n_past, 0, 1024, &n_past, nullptr, nullptr
                );
            }
        } else {
            failed = mtmd_helper_eval_chunk_single(
                vision_context, context, chunk, n_past, 0, 1024, logits_last && i + 1 == count, &n_past
            );
        }
        if (failed) {
            check_cancelled();
            throw std::runtime_error("Sico could not process the captured screen");
        }
    }
    check_cancelled();
    return n_past;
}

// Leaves the context holding exactly the system turn and returns its position count.
llama_pos restore_system_turn(const std::string & system_turn) {
    llama_memory_t memory = llama_get_memory(context);
    llama_memory_clear(memory, true);
    if (system_turn != cached_system_turn && !state_prefix.empty()) {
        cached_system_turn.clear();
        if (read_state(state_file(system_turn), cached_state, cached_positions)) {
            cached_system_turn = system_turn;
        }
    }
    if (system_turn == cached_system_turn && !cached_state.empty() &&
        llama_state_seq_set_data(context, cached_state.data(), cached_state.size(), 0) > 0
    ) {
        return cached_positions;
    }
    cached_system_turn.clear();
    llama_memory_clear(memory, true);
    const llama_pos n_past = evaluate(system_turn, nullptr, 0, false, nullptr);
    cached_state.resize(llama_state_seq_get_size(context, 0));
    if (llama_state_seq_get_data(context, cached_state.data(), cached_state.size(), 0) ==
        cached_state.size()
    ) {
        cached_system_turn = system_turn;
        cached_positions = n_past;
        if (!state_prefix.empty()) {
            write_state(state_file(system_turn), cached_state, n_past);
        }
    } else {
        cached_state.clear();
    }
    return n_past;
}

} // namespace

extern "C"
JNIEXPORT void JNICALL
Java_io_github_romanvrable_localskydive_vision_SicoVisionEngine_nativeBegin(
    JNIEnv *,
    jobject,
    jlong request_id
) {
    std::lock_guard<std::mutex> lock(engine_mutex);
    std::lock_guard<std::mutex> request_lock(request_mutex);
    active_request.store(request_id);
    cancelled.store(false);
}

extern "C"
JNIEXPORT void JNICALL
Java_io_github_romanvrable_localskydive_vision_SicoVisionEngine_nativeCancel(
    JNIEnv *,
    jobject,
    jlong request_id
) {
    std::lock_guard<std::mutex> request_lock(request_mutex);
    if (active_request.load() == request_id) {
        cancelled.store(true);
    }
}

extern "C"
JNIEXPORT jstring JNICALL
Java_io_github_romanvrable_localskydive_vision_SicoVisionEngine_nativeLoad(
    JNIEnv * env,
    jobject,
    jstring model_path,
    jstring projector_path,
    jstring backend_directory,
    jint threads,
    jint image_tokens,
    jboolean use_gpu,
    jstring state_cache
) {
    std::lock_guard<std::mutex> lock(engine_mutex);
    release_model();
    try {
        check_cancelled();
        const std::string backend_path = from_java(env, backend_directory);
        if (!backend_initialized) {
            // mtmd's default logger prints the full task and screen labels to stderr.
            mtmd_helper_log_set([](ggml_log_level, const char *, void *) {}, nullptr);
            ggml_backend_load_all_from_path(backend_path.c_str());
            llama_backend_init();
            backend_initialized = true;
        }
        // Not named like a ggml backend, so it is only loaded, and can only crash, when asked for.
        if (use_gpu && !gpu_loaded) {
            gpu_loaded = ggml_backend_load((backend_path + "/libnacht-opencl.so").c_str()) != nullptr;
        }
        ggml_backend_dev_t gpu = use_gpu ? ggml_backend_dev_by_type(GGML_BACKEND_DEVICE_TYPE_GPU) : nullptr;
        state_prefix = from_java(env, state_cache);
        if (gpu && !state_prefix.empty()) {
            state_prefix += "gpu-";
        }

        const std::string model_file = from_java(env, model_path);
        const std::string projector_file = from_java(env, projector_path);
        static ggml_backend_dev_t devices[2];
        devices[0] = gpu;
        llama_model_params model_params = llama_model_default_params();
        // An empty device list keeps everything on the CPU.
        model_params.devices = devices;
        model_params.n_gpu_layers = gpu ? 999 : 0;
        model_params.progress_callback = continue_loading;
        model = llama_model_load_from_file(model_file.c_str(), model_params);
        check_cancelled();
        if (!model) {
            throw std::runtime_error("Could not load the local Sico model");
        }

        llama_context_params context_params = llama_context_default_params();
        // Agent steps carry the system prompt, history, one screenshot and reasoning.
        context_params.n_ctx = 8192;
        context_params.n_batch = 1024;
        context_params.n_ubatch = 1024;
        context_params.n_threads = threads;
        context_params.n_threads_batch = threads;
        context_params.offload_kqv = gpu != nullptr;
        context_params.op_offload = gpu != nullptr;
        context_params.abort_callback = should_abort;
        context = llama_init_from_model(model, context_params);
        check_cancelled();
        if (!context) {
            throw std::runtime_error("Could not allocate memory for Sico inference");
        }

        mtmd_context_params vision_params = mtmd_context_params_default();
        vision_params.use_gpu = gpu != nullptr;
        vision_params.n_threads = threads;
        vision_params.warmup = false;
        vision_params.image_max_tokens = image_tokens;
        vision_params.cb_eval = vision_checkpoint;
        vision_params.progress_callback = continue_loading;
        vision_context = mtmd_init_from_file(
            projector_file.c_str(),
            model,
            vision_params
        );
        check_cancelled();
        if (!vision_context || !mtmd_support_vision(vision_context)) {
            throw std::runtime_error("The installed Sico projector does not support vision");
        }

        chat_templates = common_chat_templates_init(model, "");
        if (!chat_templates) {
            throw std::runtime_error("Could not initialize the Sico chat template");
        }
        return to_java(env, gpu ? std::string("GPU ") + ggml_backend_dev_description(gpu) : "CPU");
    } catch (const std::exception & error) {
        release_model();
        throw_java(env, error.what());
        return nullptr;
    }
}

extern "C"
JNIEXPORT jstring JNICALL
Java_io_github_romanvrable_localskydive_vision_SicoVisionEngine_nativeSystemInfo(
    JNIEnv * env,
    jobject
) {
    return to_java(env, llama_print_system_info());
}

extern "C"
JNIEXPORT jstring JNICALL
Java_io_github_romanvrable_localskydive_vision_SicoVisionEngine_nativeGenerate(
    JNIEnv * env,
    jobject,
    jbyteArray image_bytes,
    jstring system_prompt,
    jstring text_before_image,
    jstring text_after_image,
    jboolean thinking,
    jint max_tokens,
    jobject listener
) {
    std::lock_guard<std::mutex> lock(engine_mutex);
    try {
        check_cancelled();
        Progress progress(env, listener);
        if (!model || !context || !vision_context || !chat_templates) {
            throw std::runtime_error("Load the Sico vision model before analyzing a screen");
        }
        if (image_bytes == nullptr) {
            throw std::runtime_error("No screen image was provided");
        }

        const jsize image_size = env->GetArrayLength(image_bytes);
        if (image_size <= 0 || image_size > 20 * 1024 * 1024) {
            throw std::runtime_error("The captured screen image has an invalid size");
        }
        std::vector<unsigned char> image(static_cast<size_t>(image_size));
        env->GetByteArrayRegion(
            image_bytes,
            0,
            image_size,
            reinterpret_cast<jbyte *>(image.data())
        );
        if (env->ExceptionCheck()) {
            throw std::runtime_error("Could not read the captured screen image");
        }

        mtmd_helper_init_opt bitmap_options = mtmd_helper_init_opt_default();
        mtmd_helper_bitmap_wrapper media = mtmd_helper_bitmap_init_from_buf(
            vision_context,
            image.data(),
            image.size(),
            false,
            bitmap_options
        );
        std::unique_ptr<mtmd_bitmap, decltype(&mtmd_bitmap_free)> bitmap(
            media.bitmap,
            mtmd_bitmap_free
        );
        if (!bitmap) {
            throw std::runtime_error("Could not decode the captured screen image");
        }
        check_cancelled();

        const std::string prompt = format_prompt(
            from_java(env, system_prompt),
            neutralize_markers(from_java(env, text_before_image)) + mtmd_default_marker() +
                neutralize_markers(from_java(env, text_after_image)),
            thinking == JNI_TRUE
        );
        const size_t user_turn = prompt.rfind("<|im_start|>user");
        const int64_t prompt_started = ggml_time_ms();
        llama_pos n_past = 0;
        std::string rest = prompt;
        if (user_turn != std::string::npos && user_turn > 0) {
            n_past = restore_system_turn(prompt.substr(0, user_turn));
            rest = prompt.substr(user_turn);
        } else {
            llama_memory_clear(llama_get_memory(context), true);
        }
        n_past = evaluate(rest, bitmap.get(), n_past, true, &progress);
        const int64_t reply_started = ggml_time_ms();

        std::unique_ptr<llama_sampler, decltype(&llama_sampler_free)> sampler(
            llama_sampler_init_greedy(),
            llama_sampler_free
        );
        if (!sampler) {
            throw std::runtime_error("Could not initialize the Sico sampler");
        }
        std::unique_ptr<llama_batch_ext, decltype(&llama_batch_ext_free)> batch(
            llama_batch_ext_init(context),
            llama_batch_ext_free
        );
        if (!batch) {
            throw std::runtime_error("Could not allocate Sico generation buffers");
        }
        const llama_vocab * vocab = llama_model_get_vocab(model);
        std::string response;
        response.reserve(2048);
        std::vector<char> piece(256);
        int generated = 0;
        for (int i = 0; i < std::clamp(static_cast<int>(max_tokens), 1, 4096); ++i) {
            check_cancelled();
            llama_token token = llama_sampler_sample(sampler.get(), context, -1);
            llama_sampler_accept(sampler.get(), token);
            if (llama_vocab_is_eog(vocab, token)) {
                break;
            }

            int32_t piece_size = llama_token_to_piece(
                vocab,
                token,
                piece.data(),
                static_cast<int32_t>(piece.size()),
                0,
                false
            );
            if (piece_size < 0) {
                piece.resize(static_cast<size_t>(-piece_size));
                piece_size = llama_token_to_piece(
                    vocab,
                    token,
                    piece.data(),
                    static_cast<int32_t>(piece.size()),
                    0,
                    false
                );
            }
            if (piece_size > 0) {
                response.append(piece.data(), static_cast<size_t>(piece_size));
            }

            llama_batch_ext_clear(batch.get());
            const int32_t batch_index = llama_batch_ext_add_token(batch.get(), 0, token);
            const llama_pos position = n_past++;
            if (batch_index < 0 ||
                !llama_batch_ext_set_pos(batch.get(), batch_index, &position) ||
                !llama_batch_ext_set_output_logits(batch.get(), batch_index, true) ||
                llama_process(context, LLAMA_PROCESS_TYPE_DECODE, batch.get()) != 0
            ) {
                check_cancelled();
                throw std::runtime_error("Sico stopped while generating its response");
            }
            if (++generated % 4 == 0) {
                progress.on_reply(response);
            }
        }
        check_cancelled();
        if (response.empty()) {
            throw std::runtime_error("Sico returned an empty response");
        }
        progress.on_finished(
            reply_started - prompt_started - progress.image_millis(), ggml_time_ms() - reply_started, generated
        );
        return to_java(env, response);
    } catch (const std::exception & error) {
        throw_java(env, error.what());
        return nullptr;
    }
}

extern "C"
JNIEXPORT void JNICALL
Java_io_github_romanvrable_localskydive_vision_SicoVisionEngine_nativeUnload(
    JNIEnv *,
    jobject
) {
    std::lock_guard<std::mutex> lock(engine_mutex);
    release_model();
    std::lock_guard<std::mutex> request_lock(request_mutex);
    active_request.store(0);
}
