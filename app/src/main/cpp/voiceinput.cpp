#include <algorithm>
#include <cmath>
#include <map>
#include <string>
#include <vector>
#include <jni.h>
#include <unistd.h>
#include "ggml/whisper.h"
#include "defines.h"

// Text crosses JNI as plain UTF-8 bytes: JNI strings use a modified UTF-8 that breaks emoji.
static jbyteArray to_bytes(JNIEnv *env, const std::string &text) {
    const auto size = static_cast<jsize>(text.size());
    jbyteArray bytes = env->NewByteArray(size);
    if(bytes) env->SetByteArrayRegion(bytes, 0, size, reinterpret_cast<const jbyte *>(text.data()));
    return bytes;
}

static std::vector<int> language_ids(JNIEnv *env, jobjectArray languages) {
    std::vector<int> ids;
    const jsize count = env->GetArrayLength(languages);
    for(jsize i=0; i<count; i++) {
        auto language = static_cast<jstring>(env->GetObjectArrayElement(languages, i));
        const char *code = env->GetStringUTFChars(language, nullptr);
        if(!code) break;
        ids.push_back(whisper_lang_id(code));
        env->ReleaseStringUTFChars(language, code);
        env->DeleteLocalRef(language);
    }
    return ids;
}

static void throw_java(JNIEnv *env, const char *class_name, const std::string &message) {
    env->ThrowNew(env->FindClass(class_name), message.c_str());
}

struct WhisperModelState {
    JNIEnv *env;
    jobject partial_result_instance;
    jmethodID partial_result_method;
    jmethodID is_cancelled_method;
    bool cancelled = false;
    struct whisper_context *context = nullptr;

    std::vector<int> last_forbidden_languages;
    std::map<int, std::string> partial_results;
};

extern "C" JNIEXPORT jlong JNICALL
Java_org_futo_voiceinput_ggml_WhisperGGML_openFromBufferNative(JNIEnv *env, jobject, jobject buffer) {
    whisper_log_set([](ggml_log_level, const char *, void *) {}, nullptr);
    void* buffer_address = env->GetDirectBufferAddress(buffer);
    if(!buffer_address) return 0L;
    jlong buffer_capacity = env->GetDirectBufferCapacity(buffer);

    auto *state = new WhisperModelState();

    state->context = whisper_init_from_buffer(buffer_address, buffer_capacity);

    if(!state->context){
        AKLOGE("Failed to initialize whisper_context from direct buffer");
        delete state;
        return 0L;
    }

    return reinterpret_cast<jlong>(state);
}

extern "C" JNIEXPORT jbyteArray JNICALL
Java_org_futo_voiceinput_ggml_WhisperGGML_inferNative(JNIEnv *env, jobject instance, jlong handle, jfloatArray samples_array, jbyteArray prompt, jobjectArray languages, jobjectArray bail_languages, jint decoding_mode, jboolean suppress_non_speech_tokens) {
    auto *state = reinterpret_cast<WhisperModelState *>(handle);

    std::vector<int> allowed_languages = language_ids(env, languages);
    std::vector<int> forbidden_languages = language_ids(env, bail_languages);
    if(env->ExceptionCheck()) return nullptr;

    state->last_forbidden_languages = forbidden_languages;
    state->partial_results.clear();
    state->cancelled = false;

    size_t num_samples = env->GetArrayLength(samples_array);
    long num_procs = sysconf(_SC_NPROCESSORS_ONLN);
    if(num_procs < 2 || num_procs > 16) num_procs = 6; // Make sure the number is sane

    whisper_full_params wparams = whisper_full_default_params(WHISPER_SAMPLING_GREEDY);
    wparams.print_progress = false;
    wparams.print_realtime = false;
    wparams.print_special = false;
    wparams.print_timestamps = false;
    wparams.max_tokens = 256;
    wparams.n_threads = (int)num_procs;

    wparams.audio_ctx = std::min(1500, (int)ceil((double)num_samples / (double)(320.0)) + 32);
    wparams.temperature_inc = 0.0f;

    // Replicates old tflite behavior
    if(decoding_mode == 0) {
        wparams.strategy = WHISPER_SAMPLING_GREEDY;
        wparams.greedy.best_of = 1;
    } else {
        wparams.strategy = WHISPER_SAMPLING_BEAM_SEARCH;
        wparams.beam_search.beam_size = decoding_mode;
        wparams.greedy.best_of = decoding_mode;
    }


    wparams.suppress_blank = false;
    wparams.suppress_non_speech_tokens = suppress_non_speech_tokens;
    wparams.no_timestamps = num_samples <= 16000 * 30;

    if(allowed_languages.size() == 0) {
        wparams.language = nullptr;
    }else if(allowed_languages.size() == 1) {
        wparams.language = whisper_lang_str(allowed_languages[0]);
    }else{
        wparams.language = nullptr;
        wparams.allowed_langs = allowed_languages.data();
        wparams.allowed_langs_size = allowed_languages.size();
    }

    std::string prompt_str(env->GetArrayLength(prompt), '\0');
    env->GetByteArrayRegion(prompt, 0, static_cast<jsize>(prompt_str.size()), reinterpret_cast<jbyte *>(prompt_str.data()));
    wparams.initial_prompt = prompt_str.c_str();

    state->env = env;
    state->partial_result_instance = instance;
    jclass instance_class = env->GetObjectClass(instance);
    state->partial_result_method = env->GetMethodID(instance_class, "invokePartialResult", "([B)V");
    if(!state->partial_result_method) return nullptr;
    state->is_cancelled_method = env->GetMethodID(instance_class, "isCancelled", "()Z");
    if(!state->is_cancelled_method) return nullptr;

    wparams.partial_text_callback_user_data = state;
    wparams.partial_text_callback = [](struct whisper_context * ctx, struct whisper_state * state, const whisper_token_data *tokens, size_t n_tokens, void * user_data) {
        std::string partial;
        for(size_t i=0; i < n_tokens; i++) {
            bool skipping = false;
            if(tokens[i].id == whisper_token_beg(ctx) ||
               tokens[i].id == whisper_token_eot(ctx) ||
               tokens[i].id == whisper_token_nosp(ctx) ||
               tokens[i].id == whisper_token_not(ctx) ||
               tokens[i].id == whisper_token_prev(ctx) ||
               tokens[i].id == whisper_token_solm(ctx) ||
               tokens[i].id == whisper_token_sot(ctx) ||
               tokens[i].id == whisper_token_transcribe(ctx) ||
               tokens[i].id == whisper_token_translate(ctx)) skipping = true;

            // Skip timestamp token
            if(tokens[i].id >= whisper_token_beg(ctx)
               && tokens[i].id <= whisper_token_beg(ctx)+1500) {
                skipping = true;
            }

            if(skipping) continue;
            partial += whisper_token_to_str(ctx, tokens[i].id);
        }

        auto *wstate = reinterpret_cast<WhisperModelState *>(user_data);
        if(wstate->env->ExceptionCheck()) return;
        wstate->partial_results[whisper_full_n_segments_from_state(state)] = partial;

        // Add previous segment partials
        std::string final_partial;
        for(int i=0; i<whisper_full_n_segments_from_state(state); i++) {
            if(wstate->partial_results.count(i))
                final_partial.append(wstate->partial_results[i]);
        }

        final_partial.append(partial);

        jbyteArray partial_bytes = to_bytes(wstate->env, final_partial);
        if(!partial_bytes) return;
        wstate->env->CallVoidMethod(wstate->partial_result_instance, wstate->partial_result_method, partial_bytes);
        wstate->env->DeleteLocalRef(partial_bytes);
    };

    wparams.abort_callback_user_data = state;
    // whisper.cpp calls this on the inference thread, after each encode and each decode step.
    wparams.abort_callback = [](void * user_data) -> bool {
        auto *wstate = reinterpret_cast<WhisperModelState *>(user_data);

        if(wstate->env->ExceptionCheck()) return true;
        if(wstate->env->CallBooleanMethod(wstate->partial_result_instance, wstate->is_cancelled_method)) {
            wstate->cancelled = true;
            return true;
        }

        if(std::find(wstate->last_forbidden_languages.begin(),
                     wstate->last_forbidden_languages.end(),
                     whisper_full_lang_id(wstate->context)) != wstate->last_forbidden_languages.end()) {
            return true;
        }

        return false;
    };

    jfloat *samples = env->GetFloatArrayElements(samples_array, nullptr);
    if(!samples) return nullptr;
    AKLOGI("Calling whisper_full");
    int res = whisper_full(state->context, wparams, samples, (int)num_samples);
    AKLOGI("whisper_full finished");
    env->ReleaseFloatArrayElements(samples_array, samples, JNI_ABORT);

    if(env->ExceptionCheck()) return nullptr;
    if(state->cancelled) {
        throw_java(env, "java/util/concurrent/CancellationException", "Whisper inference was cancelled");
        return nullptr;
    }
    // Stopping at a forbidden language also gives a non-zero code, so it comes before the error check.
    const int language = whisper_full_lang_id(state->context);
    if(std::find(forbidden_languages.begin(), forbidden_languages.end(), language) != forbidden_languages.end()) {
        return to_bytes(env, "<>CANCELLED<> lang=" + std::string(whisper_lang_str(language)));
    }
    if(res != 0) {
        AKLOGE("WhisperGGML whisper_full failed with non-zero code %d", res);
        throw_java(env, "java/lang/IllegalStateException", "whisper_full failed: " + std::to_string(res));
        return nullptr;
    }

    whisper_print_timings(state->context);

    std::string output = "";
    const int n_segments = whisper_full_n_segments(state->context);

    for (int i = 0; i < n_segments; i++) {
        auto seg = std::string(whisper_full_get_segment_text(state->context, i));
        if(seg == " you" && i == n_segments - 1) continue;
        output.append(seg);
    }

    return to_bytes(env, output);
}

extern "C" JNIEXPORT void JNICALL
Java_org_futo_voiceinput_ggml_WhisperGGML_closeNative(JNIEnv *, jobject, jlong handle) {
    auto *state = reinterpret_cast<WhisperModelState *>(handle);
    if(!state) return;

    whisper_free(state->context);

    delete state;
}
