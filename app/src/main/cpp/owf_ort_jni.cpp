#include <android/log.h>
#include <dlfcn.h>
#include <jni.h>
#include <onnxruntime_c_api.h>
#include <pthread.h>
#include <stdarg.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

namespace {

constexpr const char* kLogTag = "OwfOrtJni";
constexpr const char* kOrtLibName = "libonnxruntime.so";
constexpr const char* kPastPrefix = "past_key_values.";
constexpr const char* kPresentPrefix = "present.";
constexpr size_t kErrBufSize = 256;

using GetApiBaseFn = const OrtApiBase* (*)();

pthread_mutex_t g_api_mutex = PTHREAD_MUTEX_INITIALIZER;
const OrtApi* g_ort_api = nullptr;

class LockGuard {
public:
    explicit LockGuard(pthread_mutex_t* m) : m_(m) { pthread_mutex_lock(m_); }
    ~LockGuard() { pthread_mutex_unlock(m_); }
    LockGuard(const LockGuard&) = delete;
    LockGuard& operator=(const LockGuard&) = delete;
private:
    pthread_mutex_t* m_;
};

void SetError(char* buf, size_t cap, const char* fmt, ...) {
    if (buf == nullptr || cap == 0) {
        return;
    }
    va_list args;
    va_start(args, fmt);
    vsnprintf(buf, cap, fmt, args);
    va_end(args);
}

char* DupStr(const char* src) {
    if (src == nullptr) {
        return nullptr;
    }
    size_t len = strlen(src);
    char* copy = static_cast<char*>(malloc(len + 1));
    if (copy != nullptr) {
        memcpy(copy, src, len + 1);
    }
    return copy;
}

const OrtApi* LoadOrtApi(char* err, size_t err_cap) {
    LockGuard lock(&g_api_mutex);
    if (g_ort_api != nullptr) {
        return g_ort_api;
    }

    void* handle = dlopen(kOrtLibName, RTLD_NOLOAD);
    if (handle == nullptr) {
        handle = dlopen(kOrtLibName, RTLD_NOW | RTLD_GLOBAL);
    }
    if (handle == nullptr) {
        const char* dlerr = dlerror();
        SetError(err, err_cap, "dlopen failed: %s", dlerr != nullptr ? dlerr : "unknown");
        return nullptr;
    }

    auto get_api_base = reinterpret_cast<GetApiBaseFn>(dlsym(handle, "OrtGetApiBase"));
    if (get_api_base == nullptr) {
        const char* dlerr = dlerror();
        SetError(err, err_cap, "dlsym OrtGetApiBase failed: %s", dlerr != nullptr ? dlerr : "unknown");
        return nullptr;
    }

    const OrtApiBase* base = get_api_base();
    if (base == nullptr) {
        SetError(err, err_cap, "OrtGetApiBase returned null");
        return nullptr;
    }

    const OrtApi* api = base->GetApi(ORT_API_VERSION);
    if (api == nullptr) {
        const char* ver = base->GetVersionString != nullptr ? base->GetVersionString() : "unknown";
        SetError(err, err_cap, "ORT GetApi(%d) returned null for runtime %s", ORT_API_VERSION, ver);
        return nullptr;
    }

    g_ort_api = api;
    return g_ort_api;
}

bool CheckStatus(const OrtApi* api, OrtStatus* status, char* err, size_t err_cap, const char* context) {
    if (status == nullptr) {
        return true;
    }
    const char* msg = api->GetErrorMessage(status);
    const char* safe_msg = msg != nullptr ? msg : "ORT error";
    SetError(err, err_cap, "%s: %s", context, safe_msg);
    __android_log_print(ANDROID_LOG_ERROR, kLogTag, "%s: %s", context, safe_msg);
    api->ReleaseStatus(status);
    return false;
}

void ThrowRuntimeException(JNIEnv* env, const char* message) {
    jclass cls = env->FindClass("java/lang/RuntimeException");
    if (cls != nullptr) {
        env->ThrowNew(cls, message != nullptr ? message : "ORT error");
    }
}

struct PastKvSlot {
    char* input_name;
    char* output_name;
    int input_index;
    int output_index;
    ONNXTensorElementDataType elem_type;
    int64_t* empty_shape;
    size_t empty_rank;
};

struct T5State {
    const OrtApi* api;
    OrtEnv* env;
    OrtSession* encoder;
    OrtSession* decoder;
    OrtMemoryInfo* mem_info;
    OrtAllocator* allocator;
    OrtRunOptions* run_options;

    char* enc_input_ids_name;
    char* enc_attention_mask_name;
    char* enc_output_name;

    char** dec_input_names;
    size_t dec_input_count;
    char** dec_output_names;
    size_t dec_output_count;

    int dec_input_ids_idx;
    int dec_enc_hidden_idx;
    int dec_enc_mask_idx;
    int dec_use_cache_idx;
    int dec_logits_idx;

    PastKvSlot* kv_slots;
    size_t kv_count;

    pthread_mutex_t session_mutex;
    pthread_mutex_t cancel_mutex;
    volatile int cancel_requested;
    OrtRunOptions* active_run_options;
};

void DestroyT5State(T5State* state) {
    if (state == nullptr) {
        return;
    }
    const OrtApi* api = state->api;
    if (api != nullptr) {
        if (state->run_options != nullptr) api->ReleaseRunOptions(state->run_options);
        if (state->mem_info != nullptr) api->ReleaseMemoryInfo(state->mem_info);
        if (state->decoder != nullptr) api->ReleaseSession(state->decoder);
        if (state->encoder != nullptr) api->ReleaseSession(state->encoder);
        if (state->env != nullptr) api->ReleaseEnv(state->env);
    }

    free(state->enc_input_ids_name);
    free(state->enc_attention_mask_name);
    free(state->enc_output_name);

    if (state->dec_input_names != nullptr) {
        for (size_t i = 0; i < state->dec_input_count; ++i) {
            free(state->dec_input_names[i]);
        }
        free(state->dec_input_names);
    }
    if (state->dec_output_names != nullptr) {
        for (size_t i = 0; i < state->dec_output_count; ++i) {
            free(state->dec_output_names[i]);
        }
        free(state->dec_output_names);
    }
    if (state->kv_slots != nullptr) {
        for (size_t i = 0; i < state->kv_count; ++i) {
            free(state->kv_slots[i].input_name);
            free(state->kv_slots[i].output_name);
            free(state->kv_slots[i].empty_shape);
        }
        free(state->kv_slots);
    }

    pthread_mutex_destroy(&state->cancel_mutex);
    pthread_mutex_destroy(&state->session_mutex);
    free(state);
}

char* JStringToDupUtf8(JNIEnv* env, jstring value) {
    if (value == nullptr) {
        return nullptr;
    }
    const char* chars = env->GetStringUTFChars(value, nullptr);
    if (chars == nullptr) {
        return nullptr;
    }
    char* copy = DupStr(chars);
    env->ReleaseStringUTFChars(value, chars);
    return copy;
}

bool IntrospectEncoder(T5State* state, char* err, size_t err_cap) {
    const OrtApi* api = state->api;
    size_t in_count = 0;
    if (!CheckStatus(api, api->SessionGetInputCount(state->encoder, &in_count), err, err_cap, "enc input count")) {
        return false;
    }
    for (size_t i = 0; i < in_count; ++i) {
        char* raw_name = nullptr;
        if (!CheckStatus(api, api->SessionGetInputName(state->encoder, i, state->allocator, &raw_name), err, err_cap, "enc input name")) {
            return false;
        }
        if (strcmp(raw_name, "input_ids") == 0) {
            free(state->enc_input_ids_name);
            state->enc_input_ids_name = DupStr(raw_name);
        } else if (strcmp(raw_name, "attention_mask") == 0) {
            free(state->enc_attention_mask_name);
            state->enc_attention_mask_name = DupStr(raw_name);
        }
        (void)api->AllocatorFree(state->allocator, raw_name);
    }
    if (state->enc_input_ids_name == nullptr) {
        SetError(err, err_cap, "Encoder missing input_ids");
        return false;
    }

    size_t out_count = 0;
    if (!CheckStatus(api, api->SessionGetOutputCount(state->encoder, &out_count), err, err_cap, "enc output count")) {
        return false;
    }
    if (out_count == 0) {
        SetError(err, err_cap, "Encoder has no outputs");
        return false;
    }
    for (size_t i = 0; i < out_count; ++i) {
        char* raw_name = nullptr;
        if (!CheckStatus(api, api->SessionGetOutputName(state->encoder, i, state->allocator, &raw_name), err, err_cap, "enc output name")) {
            return false;
        }
        bool is_target = (strcmp(raw_name, "last_hidden_state") == 0);
        if (i == 0 || is_target) {
            free(state->enc_output_name);
            state->enc_output_name = DupStr(raw_name);
        }
        (void)api->AllocatorFree(state->allocator, raw_name);
        if (is_target) {
            break;
        }
    }
    return state->enc_output_name != nullptr;
}

bool IntrospectDecoder(T5State* state, char* err, size_t err_cap) {
    const OrtApi* api = state->api;
    const size_t past_prefix_len = strlen(kPastPrefix);
    const size_t present_prefix_len = strlen(kPresentPrefix);

    size_t in_count = 0;
    if (!CheckStatus(api, api->SessionGetInputCount(state->decoder, &in_count), err, err_cap, "dec input count")) {
        return false;
    }
    state->dec_input_names = static_cast<char**>(calloc(in_count, sizeof(char*)));
    state->kv_slots = static_cast<PastKvSlot*>(calloc(in_count > 0 ? in_count : 1, sizeof(PastKvSlot)));
    if (state->dec_input_names == nullptr || state->kv_slots == nullptr) {
        SetError(err, err_cap, "Out of memory");
        return false;
    }
    state->dec_input_count = in_count;

    for (size_t i = 0; i < in_count; ++i) {
        char* raw_name = nullptr;
        if (!CheckStatus(api, api->SessionGetInputName(state->decoder, i, state->allocator, &raw_name), err, err_cap, "dec input name")) {
            return false;
        }
        state->dec_input_names[i] = DupStr(raw_name);
        if (strcmp(raw_name, "input_ids") == 0) {
            state->dec_input_ids_idx = static_cast<int>(i);
        } else if (strcmp(raw_name, "encoder_hidden_states") == 0) {
            state->dec_enc_hidden_idx = static_cast<int>(i);
        } else if (strcmp(raw_name, "encoder_attention_mask") == 0) {
            state->dec_enc_mask_idx = static_cast<int>(i);
        } else if (strcmp(raw_name, "use_cache_branch") == 0) {
            state->dec_use_cache_idx = static_cast<int>(i);
        } else if (strncmp(raw_name, kPastPrefix, past_prefix_len) == 0) {
            OrtTypeInfo* type_info = nullptr;
            if (!CheckStatus(api, api->SessionGetInputTypeInfo(state->decoder, i, &type_info), err, err_cap, "dec input type info")) {
                (void)api->AllocatorFree(state->allocator, raw_name);
                return false;
            }
            const OrtTensorTypeAndShapeInfo* tensor_info = nullptr;
            if (!CheckStatus(api, api->CastTypeInfoToTensorInfo(type_info, &tensor_info), err, err_cap, "cast tensor info")) {
                api->ReleaseTypeInfo(type_info);
                (void)api->AllocatorFree(state->allocator, raw_name);
                return false;
            }
            ONNXTensorElementDataType elem_type = ONNX_TENSOR_ELEMENT_DATA_TYPE_FLOAT;
            (void)CheckStatus(api, api->GetTensorElementType(tensor_info, &elem_type), err, err_cap, "get elem type");
            size_t rank = 0;
            if (!CheckStatus(api, api->GetDimensionsCount(tensor_info, &rank), err, err_cap, "get rank")) {
                api->ReleaseTypeInfo(type_info);
                (void)api->AllocatorFree(state->allocator, raw_name);
                return false;
            }
            size_t empty_rank = rank > 0 ? rank : 4;
            int64_t* dims = static_cast<int64_t*>(calloc(empty_rank, sizeof(int64_t)));
            int64_t* empty_shape = static_cast<int64_t*>(calloc(empty_rank, sizeof(int64_t)));
            if (dims == nullptr || empty_shape == nullptr) {
                free(dims);
                free(empty_shape);
                api->ReleaseTypeInfo(type_info);
                (void)api->AllocatorFree(state->allocator, raw_name);
                SetError(err, err_cap, "Out of memory");
                return false;
            }
            if (rank > 0) {
                for (size_t d = 0; d < rank; ++d) dims[d] = -1;
                if (!CheckStatus(api, api->GetDimensions(tensor_info, dims, rank), err, err_cap, "get dims")) {
                    free(dims);
                    free(empty_shape);
                    api->ReleaseTypeInfo(type_info);
                    (void)api->AllocatorFree(state->allocator, raw_name);
                    return false;
                }
            }
            api->ReleaseTypeInfo(type_info);

            if (empty_rank == 4) {
                empty_shape[0] = 1;
                empty_shape[1] = (rank > 1 && dims[1] > 0) ? dims[1] : 1;
                empty_shape[2] = 0;
                empty_shape[3] = (rank > 3 && dims[3] > 0) ? dims[3] : 1;
            } else {
                for (size_t d = 0; d < empty_rank; ++d) {
                    empty_shape[d] = (d < rank && dims[d] > 0) ? dims[d] : (d == 2 ? 0 : 1);
                }
            }
            free(dims);

            const char* suffix = raw_name + past_prefix_len;
            size_t out_len = present_prefix_len + strlen(suffix);
            char* out_name = static_cast<char*>(malloc(out_len + 1));
            if (out_name == nullptr) {
                free(empty_shape);
                (void)api->AllocatorFree(state->allocator, raw_name);
                SetError(err, err_cap, "Out of memory");
                return false;
            }
            memcpy(out_name, kPresentPrefix, present_prefix_len);
            memcpy(out_name + present_prefix_len, suffix, strlen(suffix) + 1);

            PastKvSlot& slot = state->kv_slots[state->kv_count++];
            slot.input_name = DupStr(raw_name);
            slot.output_name = out_name;
            slot.input_index = static_cast<int>(i);
            slot.output_index = -1;
            slot.elem_type = elem_type;
            slot.empty_shape = empty_shape;
            slot.empty_rank = empty_rank;
        }
        (void)api->AllocatorFree(state->allocator, raw_name);
    }

    if (state->dec_input_ids_idx < 0 || state->dec_enc_hidden_idx < 0) {
        SetError(err, err_cap, "Decoder missing required input_ids or encoder_hidden_states");
        return false;
    }

    size_t out_count = 0;
    if (!CheckStatus(api, api->SessionGetOutputCount(state->decoder, &out_count), err, err_cap, "dec output count")) {
        return false;
    }
    state->dec_output_names = static_cast<char**>(calloc(out_count, sizeof(char*)));
    if (state->dec_output_names == nullptr) {
        SetError(err, err_cap, "Out of memory");
        return false;
    }
    state->dec_output_count = out_count;

    for (size_t i = 0; i < out_count; ++i) {
        char* raw_name = nullptr;
        if (!CheckStatus(api, api->SessionGetOutputName(state->decoder, i, state->allocator, &raw_name), err, err_cap, "dec output name")) {
            return false;
        }
        state->dec_output_names[i] = DupStr(raw_name);
        if (strcmp(raw_name, "logits") == 0 || (i == 0 && state->dec_logits_idx < 0)) {
            state->dec_logits_idx = static_cast<int>(i);
        }
        for (size_t s = 0; s < state->kv_count; ++s) {
            if (strcmp(state->kv_slots[s].output_name, raw_name) == 0) {
                state->kv_slots[s].output_index = static_cast<int>(i);
                break;
            }
        }
        (void)api->AllocatorFree(state->allocator, raw_name);
    }

    if (state->dec_logits_idx < 0) {
        SetError(err, err_cap, "Decoder missing logits output");
        return false;
    }
    for (size_t s = 0; s < state->kv_count; ++s) {
        if (state->kv_slots[s].output_index < 0) {
            SetError(err, err_cap, "Decoder missing present output for %s", state->kv_slots[s].input_name);
            return false;
        }
    }
    return true;
}

OrtValue* CreateEmptyKvTensor(T5State* state, const PastKvSlot& slot, char* err, size_t err_cap) {
    static uint8_t dummy_byte = 0;
    OrtValue* tensor = nullptr;
    if (!CheckStatus(
            state->api,
            state->api->CreateTensorWithDataAsOrtValue(
                state->mem_info,
                &dummy_byte,
                0,
                slot.empty_shape,
                slot.empty_rank,
                slot.elem_type,
                &tensor),
            err, err_cap, "create empty kv")) {
        return nullptr;
    }
    return tensor;
}

bool ComputeArgmax(const OrtApi* api, OrtValue* logits, int64_t* out_token, char* err, size_t err_cap) {
    OrtTensorTypeAndShapeInfo* info = nullptr;
    if (!CheckStatus(api, api->GetTensorTypeAndShape(logits, &info), err, err_cap, "logits shape")) {
        return false;
    }
    size_t rank = 0;
    if (!CheckStatus(api, api->GetDimensionsCount(info, &rank), err, err_cap, "logits rank")) {
        api->ReleaseTensorTypeAndShapeInfo(info);
        return false;
    }
    if (rank < 2 || rank > 8) {
        api->ReleaseTensorTypeAndShapeInfo(info);
        SetError(err, err_cap, "Invalid logits rank");
        return false;
    }
    int64_t dims[8] = {0};
    if (!CheckStatus(api, api->GetDimensions(info, dims, rank), err, err_cap, "logits dims")) {
        api->ReleaseTensorTypeAndShapeInfo(info);
        return false;
    }
    size_t elem_count = 0;
    if (!CheckStatus(api, api->GetTensorShapeElementCount(info, &elem_count), err, err_cap, "logits count")) {
        api->ReleaseTensorTypeAndShapeInfo(info);
        return false;
    }
    api->ReleaseTensorTypeAndShapeInfo(info);

    int64_t vocab_size = dims[rank - 1];
    if (vocab_size <= 0 || elem_count == 0) {
        SetError(err, err_cap, "Invalid logits shape");
        return false;
    }

    size_t offset = elem_count - static_cast<size_t>(vocab_size);
    float* data = nullptr;
    if (!CheckStatus(api, api->GetTensorMutableData(logits, reinterpret_cast<void**>(&data)), err, err_cap, "logits data")) {
        return false;
    }
    const float* row = data + offset;
    int64_t best_idx = 0;
    float best_val = row[0];
    for (int64_t i = 1; i < vocab_size; ++i) {
        float v = row[i];
        if (v > best_val || !(best_val == best_val)) {
            best_val = v;
            best_idx = i;
        }
    }
    *out_token = best_idx;
    return true;
}

class ActiveRunGuard {
public:
    explicit ActiveRunGuard(T5State* state) : state_(state) {
        LockGuard lock(&state_->cancel_mutex);
        state_->active_run_options = state_->run_options;
        if (__atomic_load_n(&state_->cancel_requested, __ATOMIC_ACQUIRE) != 0) {
            OrtStatus* st = state_->api->RunOptionsSetTerminate(state_->run_options);
            if (st != nullptr) {
                state_->api->ReleaseStatus(st);
            }
        }
    }
    ~ActiveRunGuard() {
        LockGuard lock(&state_->cancel_mutex);
        state_->active_run_options = nullptr;
    }
private:
    T5State* state_;
};

}

extern "C" JNIEXPORT jboolean JNICALL
Java_org_openwhisperflow_app_autocorrect_OrtT5Native_nativeIsAvailable(JNIEnv*, jclass) {
    char err[kErrBufSize] = {0};
    return LoadOrtApi(err, sizeof(err)) != nullptr ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT jlong JNICALL
Java_org_openwhisperflow_app_autocorrect_OrtT5Native_nativeCreate(
    JNIEnv* env,
    jclass,
    jstring encoder_path_j,
    jstring decoder_path_j,
    jint num_threads) {
    char err[kErrBufSize] = {0};
    const OrtApi* api = LoadOrtApi(err, sizeof(err));
    if (api == nullptr) {
        ThrowRuntimeException(env, err);
        return 0;
    }

    char* encoder_path = JStringToDupUtf8(env, encoder_path_j);
    char* decoder_path = JStringToDupUtf8(env, decoder_path_j);
    if (encoder_path == nullptr || decoder_path == nullptr || encoder_path[0] == '\0' || decoder_path[0] == '\0') {
        free(encoder_path);
        free(decoder_path);
        ThrowRuntimeException(env, "Encoder or decoder path is empty");
        return 0;
    }

    auto* state = static_cast<T5State*>(calloc(1, sizeof(T5State)));
    if (state == nullptr) {
        free(encoder_path);
        free(decoder_path);
        ThrowRuntimeException(env, "Out of memory");
        return 0;
    }
    state->api = api;
    state->dec_input_ids_idx = -1;
    state->dec_enc_hidden_idx = -1;
    state->dec_enc_mask_idx = -1;
    state->dec_use_cache_idx = -1;
    state->dec_logits_idx = -1;
    pthread_mutex_init(&state->session_mutex, nullptr);
    pthread_mutex_init(&state->cancel_mutex, nullptr);

    if (!CheckStatus(api, api->CreateEnv(ORT_LOGGING_LEVEL_ERROR, "owf_autocorrect", &state->env), err, sizeof(err), "CreateEnv")) {
        free(encoder_path);
        free(decoder_path);
        DestroyT5State(state);
        ThrowRuntimeException(env, err);
        return 0;
    }

    OrtSessionOptions* options = nullptr;
    if (!CheckStatus(api, api->CreateSessionOptions(&options), err, sizeof(err), "CreateSessionOptions")) {
        free(encoder_path);
        free(decoder_path);
        DestroyT5State(state);
        ThrowRuntimeException(env, err);
        return 0;
    }

    int threads = static_cast<int>(num_threads);
    if (threads < 1) threads = 1;
    if (threads > 4) threads = 4;
    (void)CheckStatus(api, api->SetIntraOpNumThreads(options, threads), err, sizeof(err), "SetIntraOpNumThreads");
    (void)CheckStatus(api, api->SetInterOpNumThreads(options, 1), err, sizeof(err), "SetInterOpNumThreads");
    (void)CheckStatus(api, api->SetSessionGraphOptimizationLevel(options, ORT_ENABLE_ALL), err, sizeof(err), "SetOptLevel");

    bool ok = CheckStatus(api, api->CreateSession(state->env, encoder_path, options, &state->encoder), err, sizeof(err), "CreateEncoderSession") &&
              CheckStatus(api, api->CreateSession(state->env, decoder_path, options, &state->decoder), err, sizeof(err), "CreateDecoderSession");
    api->ReleaseSessionOptions(options);
    free(encoder_path);
    free(decoder_path);

    if (!ok ||
        !CheckStatus(api, api->CreateCpuMemoryInfo(OrtArenaAllocator, OrtMemTypeDefault, &state->mem_info), err, sizeof(err), "CreateCpuMemoryInfo") ||
        !CheckStatus(api, api->GetAllocatorWithDefaultOptions(&state->allocator), err, sizeof(err), "GetAllocator") ||
        !CheckStatus(api, api->CreateRunOptions(&state->run_options), err, sizeof(err), "CreateRunOptions") ||
        !IntrospectEncoder(state, err, sizeof(err)) ||
        !IntrospectDecoder(state, err, sizeof(err))) {
        DestroyT5State(state);
        ThrowRuntimeException(env, err);
        return 0;
    }

    return reinterpret_cast<jlong>(state);
}

extern "C" JNIEXPORT jlongArray JNICALL
Java_org_openwhisperflow_app_autocorrect_OrtT5Native_nativeGenerate(
    JNIEnv* env,
    jclass,
    jlong handle,
    jlongArray input_ids_j,
    jlong decoder_start_token_id,
    jlong eos_token_id,
    jint max_new_tokens) {
    auto* state = reinterpret_cast<T5State*>(handle);
    if (state == nullptr || input_ids_j == nullptr) {
        return nullptr;
    }

    LockGuard lock(&state->session_mutex);
    const OrtApi* api = state->api;
    __atomic_store_n(&state->cancel_requested, 0, __ATOMIC_RELEASE);
    OrtStatus* unset_status = api->RunOptionsUnsetTerminate(state->run_options);
    if (unset_status != nullptr) {
        api->ReleaseStatus(unset_status);
    }

    jsize seq_len = env->GetArrayLength(input_ids_j);
    if (seq_len <= 0 || max_new_tokens <= 0) {
        return env->NewLongArray(0);
    }

    size_t enc_len = static_cast<size_t>(seq_len);
    size_t dec_in_count = state->dec_input_count;
    size_t dec_out_count = state->dec_output_count;
    size_t kv_count = state->kv_count;
    size_t max_steps = static_cast<size_t>(max_new_tokens);

    int64_t* enc_ids = static_cast<int64_t*>(malloc(enc_len * sizeof(int64_t)));
    int64_t* enc_mask = static_cast<int64_t*>(malloc(enc_len * sizeof(int64_t)));
    OrtValue** past_values = static_cast<OrtValue**>(calloc(kv_count > 0 ? kv_count : 1, sizeof(OrtValue*)));
    const OrtValue** dec_inputs = static_cast<const OrtValue**>(calloc(dec_in_count, sizeof(const OrtValue*)));
    OrtValue** dec_outputs = static_cast<OrtValue**>(calloc(dec_out_count, sizeof(OrtValue*)));
    uint8_t* kept_flags = static_cast<uint8_t*>(calloc(dec_out_count, sizeof(uint8_t)));
    int64_t* generated = static_cast<int64_t*>(malloc(max_steps * sizeof(int64_t)));

    OrtValue* enc_ids_tensor = nullptr;
    OrtValue* enc_mask_tensor = nullptr;
    OrtValue* enc_hidden = nullptr;
    OrtValue* use_cache_tensor = nullptr;
    jlongArray result = nullptr;
    char err[kErrBufSize] = {0};

    if (enc_ids == nullptr || enc_mask == nullptr || past_values == nullptr ||
        dec_inputs == nullptr || dec_outputs == nullptr || kept_flags == nullptr || generated == nullptr) {
        goto cleanup;
    }

    env->GetLongArrayRegion(input_ids_j, 0, seq_len, reinterpret_cast<jlong*>(enc_ids));
    for (size_t i = 0; i < enc_len; ++i) {
        enc_mask[i] = 1;
    }

    {
        int64_t enc_shape[2] = {1, static_cast<int64_t>(seq_len)};
        if (!CheckStatus(api, api->CreateTensorWithDataAsOrtValue(
                             state->mem_info, enc_ids, enc_len * sizeof(int64_t),
                             enc_shape, 2, ONNX_TENSOR_ELEMENT_DATA_TYPE_INT64, &enc_ids_tensor),
                         err, sizeof(err), "enc input_ids tensor")) {
            goto cleanup;
        }
        if (!CheckStatus(api, api->CreateTensorWithDataAsOrtValue(
                             state->mem_info, enc_mask, enc_len * sizeof(int64_t),
                             enc_shape, 2, ONNX_TENSOR_ELEMENT_DATA_TYPE_INT64, &enc_mask_tensor),
                         err, sizeof(err), "enc attention_mask tensor")) {
            goto cleanup;
        }

        const char* enc_in_names[2] = {state->enc_input_ids_name, state->enc_attention_mask_name};
        const OrtValue* enc_in_vals[2] = {enc_ids_tensor, enc_mask_tensor};
        size_t enc_in_count = state->enc_attention_mask_name != nullptr ? 2 : 1;
        const char* enc_out_names[1] = {state->enc_output_name};
        {
            ActiveRunGuard guard(state);
            if (!CheckStatus(api, api->Run(
                                 state->encoder, state->run_options,
                                 enc_in_names, enc_in_vals, enc_in_count,
                                 enc_out_names, 1, &enc_hidden),
                             err, sizeof(err), "encoder Run")) {
                goto cleanup;
            }
        }
    }

    for (size_t s = 0; s < kv_count; ++s) {
        past_values[s] = CreateEmptyKvTensor(state, state->kv_slots[s], err, sizeof(err));
        if (past_values[s] == nullptr) {
            goto cleanup;
        }
    }

    {
        int64_t current_token = static_cast<int64_t>(decoder_start_token_id);
        int64_t dec_ids_shape[2] = {1, 1};
        int64_t bool_shape[1] = {1};
        bool use_cache_flag = false;

        if (state->dec_use_cache_idx >= 0) {
            if (!CheckStatus(api, api->CreateTensorWithDataAsOrtValue(
                                 state->mem_info, &use_cache_flag, sizeof(bool),
                                 bool_shape, 1, ONNX_TENSOR_ELEMENT_DATA_TYPE_BOOL, &use_cache_tensor),
                             err, sizeof(err), "use_cache tensor")) {
                goto cleanup;
            }
        }

        dec_inputs[state->dec_enc_hidden_idx] = enc_hidden;
        if (state->dec_enc_mask_idx >= 0) {
            dec_inputs[state->dec_enc_mask_idx] = enc_mask_tensor;
        }
        if (state->dec_use_cache_idx >= 0) {
            dec_inputs[state->dec_use_cache_idx] = use_cache_tensor;
        }

        size_t gen_count = 0;
        for (size_t step = 0; step < max_steps; ++step) {
            if (__atomic_load_n(&state->cancel_requested, __ATOMIC_ACQUIRE) != 0) {
                goto cleanup;
            }

            OrtValue* dec_ids_tensor = nullptr;
            if (!CheckStatus(api, api->CreateTensorWithDataAsOrtValue(
                                 state->mem_info, &current_token, sizeof(int64_t),
                                 dec_ids_shape, 2, ONNX_TENSOR_ELEMENT_DATA_TYPE_INT64, &dec_ids_tensor),
                             err, sizeof(err), "dec input_ids tensor")) {
                goto cleanup;
            }

            dec_inputs[state->dec_input_ids_idx] = dec_ids_tensor;
            use_cache_flag = (step > 0);
            for (size_t s = 0; s < kv_count; ++s) {
                dec_inputs[state->kv_slots[s].input_index] = past_values[s];
            }

            memset(dec_outputs, 0, dec_out_count * sizeof(OrtValue*));
            bool run_ok;
            {
                ActiveRunGuard guard(state);
                run_ok = CheckStatus(
                    api,
                    api->Run(
                        state->decoder, state->run_options,
                        const_cast<const char* const*>(state->dec_input_names), dec_inputs, dec_in_count,
                        const_cast<const char* const*>(state->dec_output_names), dec_out_count, dec_outputs),
                    err, sizeof(err), "decoder Run");
            }
            api->ReleaseValue(dec_ids_tensor);

            if (!run_ok) {
                for (size_t i = 0; i < dec_out_count; ++i) {
                    if (dec_outputs[i] != nullptr) api->ReleaseValue(dec_outputs[i]);
                }
                goto cleanup;
            }

            int64_t next_token = eos_token_id;
            OrtValue* logits = dec_outputs[state->dec_logits_idx];
            bool ok = logits != nullptr && ComputeArgmax(api, logits, &next_token, err, sizeof(err));

            memset(kept_flags, 0, dec_out_count * sizeof(uint8_t));
            for (size_t s = 0; s < kv_count; ++s) {
                int out_idx = state->kv_slots[s].output_index;
                OrtValue* next_kv = dec_outputs[out_idx];
                if (next_kv != nullptr) {
                    if (past_values[s] != nullptr && past_values[s] != next_kv) {
                        api->ReleaseValue(past_values[s]);
                    }
                    past_values[s] = next_kv;
                    kept_flags[out_idx] = 1;
                }
            }
            for (size_t i = 0; i < dec_out_count; ++i) {
                if (kept_flags[i] == 0 && dec_outputs[i] != nullptr) {
                    api->ReleaseValue(dec_outputs[i]);
                }
            }

            if (!ok) {
                goto cleanup;
            }
            if (next_token == eos_token_id) {
                break;
            }
            generated[gen_count++] = next_token;
            current_token = next_token;
        }

        result = env->NewLongArray(static_cast<jsize>(gen_count));
        if (result != nullptr && gen_count > 0) {
            env->SetLongArrayRegion(result, 0, static_cast<jsize>(gen_count),
                                    reinterpret_cast<const jlong*>(generated));
        }
    }

cleanup:
    if (use_cache_tensor != nullptr) api->ReleaseValue(use_cache_tensor);
    if (past_values != nullptr) {
        for (size_t s = 0; s < kv_count; ++s) {
            if (past_values[s] != nullptr) api->ReleaseValue(past_values[s]);
        }
    }
    if (enc_hidden != nullptr) api->ReleaseValue(enc_hidden);
    if (enc_mask_tensor != nullptr) api->ReleaseValue(enc_mask_tensor);
    if (enc_ids_tensor != nullptr) api->ReleaseValue(enc_ids_tensor);

    free(generated);
    free(kept_flags);
    free(dec_outputs);
    free(dec_inputs);
    free(past_values);
    free(enc_mask);
    free(enc_ids);
    return result;
}

extern "C" JNIEXPORT void JNICALL
Java_org_openwhisperflow_app_autocorrect_OrtT5Native_nativeCancel(JNIEnv*, jclass, jlong handle) {
    auto* state = reinterpret_cast<T5State*>(handle);
    if (state == nullptr) {
        return;
    }
    __atomic_store_n(&state->cancel_requested, 1, __ATOMIC_RELEASE);
    LockGuard lock(&state->cancel_mutex);
    if (state->active_run_options != nullptr) {
        OrtStatus* st = state->api->RunOptionsSetTerminate(state->active_run_options);
        if (st != nullptr) {
            state->api->ReleaseStatus(st);
        }
    }
}

extern "C" JNIEXPORT void JNICALL
Java_org_openwhisperflow_app_autocorrect_OrtT5Native_nativeRelease(JNIEnv*, jclass, jlong handle) {
    auto* state = reinterpret_cast<T5State*>(handle);
    if (state == nullptr) {
        return;
    }
    {
        LockGuard lock(&state->session_mutex);
        __atomic_store_n(&state->cancel_requested, 1, __ATOMIC_RELEASE);
    }
    DestroyT5State(state);
}

// ============================================================================
// Causal autoregressive LM runner (e.g. LFM2.5-350M hybrid conv + GQA ONNX)
// ============================================================================

namespace {

constexpr const char* kPastConvPrefix = "past_conv.";
constexpr const char* kPresentConvPrefix = "present_conv.";

float Fp16ToFp32(uint16_t h) {
    uint32_t sign = static_cast<uint32_t>(h & 0x8000u) << 16;
    uint32_t exp = (h >> 10) & 0x1Fu;
    uint32_t mant = h & 0x03FFu;
    uint32_t bits;
    if (exp == 0) {
        if (mant == 0) {
            bits = sign;
        } else {
            exp = 1;
            while ((mant & 0x0400u) == 0) {
                mant <<= 1;
                exp--;
            }
            mant &= 0x03FFu;
            bits = sign | ((exp + 127 - 15) << 23) | (mant << 13);
        }
    } else if (exp == 31) {
        bits = sign | 0x7F800000u | (mant << 13);
    } else {
        bits = sign | ((exp + 127 - 15) << 23) | (mant << 13);
    }
    float out;
    memcpy(&out, &bits, sizeof(out));
    return out;
}

size_t TensorElementSize(ONNXTensorElementDataType elem_type) {
    switch (elem_type) {
        case ONNX_TENSOR_ELEMENT_DATA_TYPE_FLOAT16:
        case ONNX_TENSOR_ELEMENT_DATA_TYPE_BFLOAT16:
            return 2;
        case ONNX_TENSOR_ELEMENT_DATA_TYPE_FLOAT:
        case ONNX_TENSOR_ELEMENT_DATA_TYPE_INT32:
            return 4;
        case ONNX_TENSOR_ELEMENT_DATA_TYPE_DOUBLE:
        case ONNX_TENSOR_ELEMENT_DATA_TYPE_INT64:
            return 8;
        default:
            return 4;
    }
}

struct CausalStateSlot {
    char* input_name;
    char* output_name;
    int input_index;
    int output_index;
    ONNXTensorElementDataType elem_type;
    int64_t* init_shape;
    size_t rank;
    size_t init_byte_count;
};

struct CausalState {
    const OrtApi* api;
    OrtEnv* env;
    OrtSession* session;
    OrtMemoryInfo* mem_info;
    OrtAllocator* allocator;
    OrtRunOptions* run_options;

    char** input_names;
    size_t input_count;
    char** output_names;
    size_t output_count;

    int input_ids_idx;
    int attention_mask_idx;
    int position_ids_idx;
    int num_logits_to_keep_idx;
    int logits_idx;

    CausalStateSlot* slots;
    size_t slot_count;

    pthread_mutex_t session_mutex;
    pthread_mutex_t cancel_mutex;
    volatile int cancel_requested;
    OrtRunOptions* active_run_options;
};

void DestroyCausalState(CausalState* state) {
    if (state == nullptr) {
        return;
    }
    const OrtApi* api = state->api;
    if (api != nullptr) {
        if (state->run_options != nullptr) api->ReleaseRunOptions(state->run_options);
        if (state->mem_info != nullptr) api->ReleaseMemoryInfo(state->mem_info);
        if (state->session != nullptr) api->ReleaseSession(state->session);
        if (state->env != nullptr) api->ReleaseEnv(state->env);
    }

    if (state->input_names != nullptr) {
        for (size_t i = 0; i < state->input_count; ++i) {
            free(state->input_names[i]);
        }
        free(state->input_names);
    }
    if (state->output_names != nullptr) {
        for (size_t i = 0; i < state->output_count; ++i) {
            free(state->output_names[i]);
        }
        free(state->output_names);
    }
    if (state->slots != nullptr) {
        for (size_t i = 0; i < state->slot_count; ++i) {
            free(state->slots[i].input_name);
            free(state->slots[i].output_name);
            free(state->slots[i].init_shape);
        }
        free(state->slots);
    }

    pthread_mutex_destroy(&state->cancel_mutex);
    pthread_mutex_destroy(&state->session_mutex);
    free(state);
}

bool IntrospectCausalSession(CausalState* state, char* err, size_t err_cap) {
    const OrtApi* api = state->api;
    const size_t past_kv_len = strlen(kPastPrefix);
    const size_t present_kv_len = strlen(kPresentPrefix);
    const size_t past_conv_len = strlen(kPastConvPrefix);
    const size_t present_conv_len = strlen(kPresentConvPrefix);

    size_t in_count = 0;
    if (!CheckStatus(api, api->SessionGetInputCount(state->session, &in_count), err, err_cap, "causal input count")) {
        return false;
    }
    state->input_names = static_cast<char**>(calloc(in_count > 0 ? in_count : 1, sizeof(char*)));
    state->slots = static_cast<CausalStateSlot*>(calloc(in_count > 0 ? in_count : 1, sizeof(CausalStateSlot)));
    if (state->input_names == nullptr || state->slots == nullptr) {
        SetError(err, err_cap, "Out of memory");
        return false;
    }
    state->input_count = in_count;

    for (size_t i = 0; i < in_count; ++i) {
        char* raw_name = nullptr;
        if (!CheckStatus(api, api->SessionGetInputName(state->session, i, state->allocator, &raw_name), err, err_cap, "causal input name")) {
            return false;
        }
        state->input_names[i] = DupStr(raw_name);
        if (strcmp(raw_name, "input_ids") == 0) {
            state->input_ids_idx = static_cast<int>(i);
        } else if (strcmp(raw_name, "attention_mask") == 0) {
            state->attention_mask_idx = static_cast<int>(i);
        } else if (strcmp(raw_name, "position_ids") == 0) {
            state->position_ids_idx = static_cast<int>(i);
        } else if (strcmp(raw_name, "num_logits_to_keep") == 0) {
            state->num_logits_to_keep_idx = static_cast<int>(i);
        } else {
            bool is_conv = (strncmp(raw_name, kPastConvPrefix, past_conv_len) == 0);
            bool is_kv = (strncmp(raw_name, kPastPrefix, past_kv_len) == 0);
            if (is_conv || is_kv) {
                OrtTypeInfo* type_info = nullptr;
                if (!CheckStatus(api, api->SessionGetInputTypeInfo(state->session, i, &type_info), err, err_cap, "causal type info")) {
                    (void)api->AllocatorFree(state->allocator, raw_name);
                    return false;
                }
                const OrtTensorTypeAndShapeInfo* tensor_info = nullptr;
                if (!CheckStatus(api, api->CastTypeInfoToTensorInfo(type_info, &tensor_info), err, err_cap, "causal cast tensor info")) {
                    api->ReleaseTypeInfo(type_info);
                    (void)api->AllocatorFree(state->allocator, raw_name);
                    return false;
                }
                ONNXTensorElementDataType elem_type = ONNX_TENSOR_ELEMENT_DATA_TYPE_FLOAT;
                (void)CheckStatus(api, api->GetTensorElementType(tensor_info, &elem_type), err, err_cap, "causal elem type");
                size_t rank = 0;
                if (!CheckStatus(api, api->GetDimensionsCount(tensor_info, &rank), err, err_cap, "causal rank")) {
                    api->ReleaseTypeInfo(type_info);
                    (void)api->AllocatorFree(state->allocator, raw_name);
                    return false;
                }
                int64_t* dims = static_cast<int64_t*>(calloc(rank > 0 ? rank : 1, sizeof(int64_t)));
                int64_t* init_shape = static_cast<int64_t*>(calloc(rank > 0 ? rank : 1, sizeof(int64_t)));
                if (dims == nullptr || init_shape == nullptr) {
                    free(dims);
                    free(init_shape);
                    api->ReleaseTypeInfo(type_info);
                    (void)api->AllocatorFree(state->allocator, raw_name);
                    SetError(err, err_cap, "Out of memory");
                    return false;
                }
                if (rank > 0) {
                    for (size_t d = 0; d < rank; ++d) dims[d] = -1;
                    if (!CheckStatus(api, api->GetDimensions(tensor_info, dims, rank), err, err_cap, "causal dims")) {
                        free(dims);
                        free(init_shape);
                        api->ReleaseTypeInfo(type_info);
                        (void)api->AllocatorFree(state->allocator, raw_name);
                        return false;
                    }
                }
                api->ReleaseTypeInfo(type_info);

                size_t elem_count = 1;
                for (size_t d = 0; d < rank; ++d) {
                    if (dims[d] > 0) {
                        init_shape[d] = dims[d];
                    } else if (d == 0) {
                        init_shape[d] = 1;
                    } else {
                        init_shape[d] = 0;
                    }
                    elem_count *= static_cast<size_t>(init_shape[d]);
                }
                free(dims);

                const char* out_prefix = is_conv ? kPresentConvPrefix : kPresentPrefix;
                size_t out_prefix_len = is_conv ? present_conv_len : present_kv_len;
                const char* suffix = raw_name + (is_conv ? past_conv_len : past_kv_len);
                size_t suffix_len = strlen(suffix);
                char* out_name = static_cast<char*>(malloc(out_prefix_len + suffix_len + 1));
                if (out_name == nullptr) {
                    free(init_shape);
                    (void)api->AllocatorFree(state->allocator, raw_name);
                    SetError(err, err_cap, "Out of memory");
                    return false;
                }
                memcpy(out_name, out_prefix, out_prefix_len);
                memcpy(out_name + out_prefix_len, suffix, suffix_len + 1);

                CausalStateSlot& slot = state->slots[state->slot_count++];
                slot.input_name = DupStr(raw_name);
                slot.output_name = out_name;
                slot.input_index = static_cast<int>(i);
                slot.output_index = -1;
                slot.elem_type = elem_type;
                slot.init_shape = init_shape;
                slot.rank = rank;
                slot.init_byte_count = elem_count * TensorElementSize(elem_type);
            }
        }
        (void)api->AllocatorFree(state->allocator, raw_name);
    }

    if (state->input_ids_idx < 0) {
        SetError(err, err_cap, "Causal model missing input_ids");
        return false;
    }

    size_t out_count = 0;
    if (!CheckStatus(api, api->SessionGetOutputCount(state->session, &out_count), err, err_cap, "causal output count")) {
        return false;
    }
    state->output_names = static_cast<char**>(calloc(out_count > 0 ? out_count : 1, sizeof(char*)));
    if (state->output_names == nullptr) {
        SetError(err, err_cap, "Out of memory");
        return false;
    }
    state->output_count = out_count;

    for (size_t i = 0; i < out_count; ++i) {
        char* raw_name = nullptr;
        if (!CheckStatus(api, api->SessionGetOutputName(state->session, i, state->allocator, &raw_name), err, err_cap, "causal output name")) {
            return false;
        }
        state->output_names[i] = DupStr(raw_name);
        if (strcmp(raw_name, "logits") == 0 || (i == 0 && state->logits_idx < 0)) {
            state->logits_idx = static_cast<int>(i);
        }
        for (size_t s = 0; s < state->slot_count; ++s) {
            if (strcmp(state->slots[s].output_name, raw_name) == 0) {
                state->slots[s].output_index = static_cast<int>(i);
                break;
            }
        }
        (void)api->AllocatorFree(state->allocator, raw_name);
    }

    if (state->logits_idx < 0) {
        SetError(err, err_cap, "Causal model missing logits output");
        return false;
    }
    for (size_t s = 0; s < state->slot_count; ++s) {
        if (state->slots[s].output_index < 0) {
            SetError(err, err_cap, "Causal model missing output for %s", state->slots[s].input_name);
            return false;
        }
    }
    return true;
}

bool ComputeArgmaxAnyFloat(const OrtApi* api, OrtValue* logits, int64_t* out_token, char* err, size_t err_cap) {
    OrtTensorTypeAndShapeInfo* info = nullptr;
    if (!CheckStatus(api, api->GetTensorTypeAndShape(logits, &info), err, err_cap, "causal logits shape")) {
        return false;
    }
    ONNXTensorElementDataType elem_type = ONNX_TENSOR_ELEMENT_DATA_TYPE_UNDEFINED;
    if (!CheckStatus(api, api->GetTensorElementType(info, &elem_type), err, err_cap, "causal logits dtype")) {
        api->ReleaseTensorTypeAndShapeInfo(info);
        return false;
    }
    size_t rank = 0;
    if (!CheckStatus(api, api->GetDimensionsCount(info, &rank), err, err_cap, "causal logits rank")) {
        api->ReleaseTensorTypeAndShapeInfo(info);
        return false;
    }
    if (rank < 2 || rank > 8) {
        api->ReleaseTensorTypeAndShapeInfo(info);
        SetError(err, err_cap, "Invalid logits rank");
        return false;
    }
    int64_t dims[8] = {0};
    if (!CheckStatus(api, api->GetDimensions(info, dims, rank), err, err_cap, "causal logits dims")) {
        api->ReleaseTensorTypeAndShapeInfo(info);
        return false;
    }
    size_t elem_count = 0;
    if (!CheckStatus(api, api->GetTensorShapeElementCount(info, &elem_count), err, err_cap, "causal logits count")) {
        api->ReleaseTensorTypeAndShapeInfo(info);
        return false;
    }
    api->ReleaseTensorTypeAndShapeInfo(info);

    int64_t vocab_size = dims[rank - 1];
    if (vocab_size <= 0 || elem_count == 0) {
        SetError(err, err_cap, "Invalid logits shape");
        return false;
    }

    size_t offset = elem_count - static_cast<size_t>(vocab_size);
    void* raw = nullptr;
    if (!CheckStatus(api, api->GetTensorMutableData(logits, &raw), err, err_cap, "causal logits data")) {
        return false;
    }

    int64_t best_idx = 0;
    if (elem_type == ONNX_TENSOR_ELEMENT_DATA_TYPE_FLOAT) {
        const float* row = static_cast<const float*>(raw) + offset;
        float best_val = row[0];
        for (int64_t i = 1; i < vocab_size; ++i) {
            float v = row[i];
            if (v > best_val || !(best_val == best_val)) {
                best_val = v;
                best_idx = i;
            }
        }
    } else if (elem_type == ONNX_TENSOR_ELEMENT_DATA_TYPE_FLOAT16) {
        const uint16_t* row = static_cast<const uint16_t*>(raw) + offset;
        float best_val = Fp16ToFp32(row[0]);
        for (int64_t i = 1; i < vocab_size; ++i) {
            float v = Fp16ToFp32(row[i]);
            if (v > best_val || !(best_val == best_val)) {
                best_val = v;
                best_idx = i;
            }
        }
    } else {
        SetError(err, err_cap, "Unsupported logits element type %d", static_cast<int>(elem_type));
        return false;
    }

    *out_token = best_idx;
    return true;
}

bool IsStopToken(int64_t token, const int64_t* stop_ids, size_t stop_count) {
    for (size_t i = 0; i < stop_count; ++i) {
        if (stop_ids[i] == token) {
            return true;
        }
    }
    return false;
}

class CausalActiveRunGuard {
public:
    explicit CausalActiveRunGuard(CausalState* state) : state_(state) {
        LockGuard lock(&state_->cancel_mutex);
        state_->active_run_options = state_->run_options;
        if (__atomic_load_n(&state_->cancel_requested, __ATOMIC_ACQUIRE) != 0) {
            OrtStatus* st = state_->api->RunOptionsSetTerminate(state_->run_options);
            if (st != nullptr) {
                state_->api->ReleaseStatus(st);
            }
        }
    }
    ~CausalActiveRunGuard() {
        LockGuard lock(&state_->cancel_mutex);
        state_->active_run_options = nullptr;
    }
private:
    CausalState* state_;
};

}  // namespace

extern "C" JNIEXPORT jboolean JNICALL
Java_org_openwhisperflow_app_autocorrect_OrtCausalNative_nativeIsAvailable(JNIEnv*, jclass) {
    char err[kErrBufSize] = {0};
    return LoadOrtApi(err, sizeof(err)) != nullptr ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT jlong JNICALL
Java_org_openwhisperflow_app_autocorrect_OrtCausalNative_nativeCreate(
    JNIEnv* env,
    jclass,
    jstring model_path_j,
    jint num_threads) {
    char err[kErrBufSize] = {0};
    const OrtApi* api = LoadOrtApi(err, sizeof(err));
    if (api == nullptr) {
        ThrowRuntimeException(env, err);
        return 0;
    }

    char* model_path = JStringToDupUtf8(env, model_path_j);
    if (model_path == nullptr || model_path[0] == '\0') {
        free(model_path);
        ThrowRuntimeException(env, "Causal model path is empty");
        return 0;
    }

    auto* state = static_cast<CausalState*>(calloc(1, sizeof(CausalState)));
    if (state == nullptr) {
        free(model_path);
        ThrowRuntimeException(env, "Out of memory");
        return 0;
    }
    state->api = api;
    state->input_ids_idx = -1;
    state->attention_mask_idx = -1;
    state->position_ids_idx = -1;
    state->num_logits_to_keep_idx = -1;
    state->logits_idx = -1;
    pthread_mutex_init(&state->session_mutex, nullptr);
    pthread_mutex_init(&state->cancel_mutex, nullptr);

    if (!CheckStatus(api, api->CreateEnv(ORT_LOGGING_LEVEL_ERROR, "owf_causal_autocorrect", &state->env), err, sizeof(err), "CreateEnv")) {
        free(model_path);
        DestroyCausalState(state);
        ThrowRuntimeException(env, err);
        return 0;
    }

    OrtSessionOptions* options = nullptr;
    if (!CheckStatus(api, api->CreateSessionOptions(&options), err, sizeof(err), "CreateSessionOptions")) {
        free(model_path);
        DestroyCausalState(state);
        ThrowRuntimeException(env, err);
        return 0;
    }

    int threads = static_cast<int>(num_threads);
    if (threads < 1) threads = 1;
    if (threads > 4) threads = 4;
    (void)CheckStatus(api, api->SetIntraOpNumThreads(options, threads), err, sizeof(err), "SetIntraOpNumThreads");
    (void)CheckStatus(api, api->SetInterOpNumThreads(options, 1), err, sizeof(err), "SetInterOpNumThreads");
    (void)CheckStatus(api, api->SetSessionGraphOptimizationLevel(options, ORT_ENABLE_ALL), err, sizeof(err), "SetOptLevel");

    bool ok = CheckStatus(api, api->CreateSession(state->env, model_path, options, &state->session), err, sizeof(err), "CreateCausalSession");
    api->ReleaseSessionOptions(options);
    free(model_path);

    if (!ok ||
        !CheckStatus(api, api->CreateCpuMemoryInfo(OrtArenaAllocator, OrtMemTypeDefault, &state->mem_info), err, sizeof(err), "CreateCpuMemoryInfo") ||
        !CheckStatus(api, api->GetAllocatorWithDefaultOptions(&state->allocator), err, sizeof(err), "GetAllocator") ||
        !CheckStatus(api, api->CreateRunOptions(&state->run_options), err, sizeof(err), "CreateRunOptions") ||
        !IntrospectCausalSession(state, err, sizeof(err))) {
        DestroyCausalState(state);
        ThrowRuntimeException(env, err);
        return 0;
    }

    __android_log_print(
        ANDROID_LOG_INFO,
        kLogTag,
        "Causal session loaded: slots=%zu threads=%d keep_idx=%d pos_idx=%d",
        state->slot_count,
        threads,
        state->num_logits_to_keep_idx,
        state->position_ids_idx);

    return reinterpret_cast<jlong>(state);
}

extern "C" JNIEXPORT jlongArray JNICALL
Java_org_openwhisperflow_app_autocorrect_OrtCausalNative_nativeGenerate(
    JNIEnv* env,
    jclass,
    jlong handle,
    jlongArray input_ids_j,
    jlongArray stop_token_ids_j,
    jint max_new_tokens) {
    auto* state = reinterpret_cast<CausalState*>(handle);
    if (state == nullptr || input_ids_j == nullptr) {
        return nullptr;
    }

    LockGuard lock(&state->session_mutex);
    const OrtApi* api = state->api;
    __atomic_store_n(&state->cancel_requested, 0, __ATOMIC_RELEASE);
    OrtStatus* unset_status = api->RunOptionsUnsetTerminate(state->run_options);
    if (unset_status != nullptr) {
        api->ReleaseStatus(unset_status);
    }

    jsize seq_len = env->GetArrayLength(input_ids_j);
    if (seq_len <= 0 || max_new_tokens <= 0) {
        return env->NewLongArray(0);
    }

    size_t prompt_len = static_cast<size_t>(seq_len);
    size_t max_steps = static_cast<size_t>(max_new_tokens);
    size_t max_total_len = prompt_len + max_steps;
    size_t in_count = state->input_count;
    size_t out_count = state->output_count;
    size_t slot_count = state->slot_count;

    size_t stop_count = stop_token_ids_j != nullptr ? static_cast<size_t>(env->GetArrayLength(stop_token_ids_j)) : 0;
    int64_t* stop_ids = stop_count > 0 ? static_cast<int64_t*>(malloc(stop_count * sizeof(int64_t))) : nullptr;
    if (stop_count > 0 && stop_ids != nullptr) {
        env->GetLongArrayRegion(stop_token_ids_j, 0, static_cast<jsize>(stop_count), reinterpret_cast<jlong*>(stop_ids));
    }

    int64_t* prompt_ids = static_cast<int64_t*>(malloc(prompt_len * sizeof(int64_t)));
    int64_t* attn_mask = static_cast<int64_t*>(malloc(max_total_len * sizeof(int64_t)));
    int64_t* pos_ids = state->position_ids_idx >= 0 ? static_cast<int64_t*>(malloc(max_total_len * sizeof(int64_t))) : nullptr;
    OrtValue** state_values = static_cast<OrtValue**>(calloc(slot_count > 0 ? slot_count : 1, sizeof(OrtValue*)));
    void** init_buffers = static_cast<void**>(calloc(slot_count > 0 ? slot_count : 1, sizeof(void*)));
    const OrtValue** in_vals = static_cast<const OrtValue**>(calloc(in_count, sizeof(const OrtValue*)));
    OrtValue** out_vals = static_cast<OrtValue**>(calloc(out_count, sizeof(OrtValue*)));
    uint8_t* kept_flags = static_cast<uint8_t*>(calloc(out_count, sizeof(uint8_t)));
    int64_t* generated = static_cast<int64_t*>(malloc(max_steps * sizeof(int64_t)));

    OrtValue* keep_tensor = nullptr;
    jlongArray result = nullptr;
    char err[kErrBufSize] = {0};
    static uint8_t dummy_byte = 0;

    if (prompt_ids == nullptr || attn_mask == nullptr || state_values == nullptr || init_buffers == nullptr ||
        in_vals == nullptr || out_vals == nullptr || kept_flags == nullptr || generated == nullptr ||
        (state->position_ids_idx >= 0 && pos_ids == nullptr)) {
        goto cleanup;
    }

    env->GetLongArrayRegion(input_ids_j, 0, seq_len, reinterpret_cast<jlong*>(prompt_ids));
    for (size_t i = 0; i < max_total_len; ++i) {
        attn_mask[i] = 1;
        if (pos_ids != nullptr) {
            pos_ids[i] = static_cast<int64_t>(i);
        }
    }

    for (size_t s = 0; s < slot_count; ++s) {
        const CausalStateSlot& slot = state->slots[s];
        void* data_ptr = &dummy_byte;
        if (slot.init_byte_count > 0) {
            init_buffers[s] = calloc(1, slot.init_byte_count);
            if (init_buffers[s] == nullptr) {
                goto cleanup;
            }
            data_ptr = init_buffers[s];
        }
        if (!CheckStatus(
                api,
                api->CreateTensorWithDataAsOrtValue(
                    state->mem_info,
                    data_ptr,
                    slot.init_byte_count,
                    slot.init_shape,
                    slot.rank,
                    slot.elem_type,
                    &state_values[s]),
                err, sizeof(err), "causal init state tensor")) {
            goto cleanup;
        }
    }

    {
        int64_t one = 1;
        if (state->num_logits_to_keep_idx >= 0) {
            if (!CheckStatus(
                    api,
                    api->CreateTensorWithDataAsOrtValue(
                        state->mem_info,
                        &one,
                        sizeof(int64_t),
                        nullptr,
                        0,
                        ONNX_TENSOR_ELEMENT_DATA_TYPE_INT64,
                        &keep_tensor),
                    err, sizeof(err), "causal keep tensor")) {
                goto cleanup;
            }
        }

        int64_t current_token = 0;
        size_t total_len = prompt_len;
        size_t gen_count = 0;

        for (size_t step = 0; step < max_steps; ++step) {
            if (__atomic_load_n(&state->cancel_requested, __ATOMIC_ACQUIRE) != 0) {
                goto cleanup;
            }

            int64_t step_seq = (step == 0) ? static_cast<int64_t>(prompt_len) : 1;
            int64_t ids_shape[2] = {1, step_seq};
            int64_t mask_shape[2] = {1, static_cast<int64_t>(total_len)};
            void* ids_ptr = (step == 0) ? static_cast<void*>(prompt_ids) : static_cast<void*>(&current_token);

            OrtValue* ids_tensor = nullptr;
            OrtValue* mask_tensor = nullptr;
            OrtValue* pos_tensor = nullptr;

            if (!CheckStatus(
                    api,
                    api->CreateTensorWithDataAsOrtValue(
                        state->mem_info, ids_ptr, static_cast<size_t>(step_seq) * sizeof(int64_t),
                        ids_shape, 2, ONNX_TENSOR_ELEMENT_DATA_TYPE_INT64, &ids_tensor),
                    err, sizeof(err), "causal input_ids tensor")) {
                goto cleanup;
            }

            if (state->attention_mask_idx >= 0) {
                if (!CheckStatus(
                        api,
                        api->CreateTensorWithDataAsOrtValue(
                            state->mem_info, attn_mask, total_len * sizeof(int64_t),
                            mask_shape, 2, ONNX_TENSOR_ELEMENT_DATA_TYPE_INT64, &mask_tensor),
                        err, sizeof(err), "causal attention_mask tensor")) {
                    api->ReleaseValue(ids_tensor);
                    goto cleanup;
                }
            }

            if (state->position_ids_idx >= 0) {
                int64_t* pos_ptr = (step == 0) ? pos_ids : (pos_ids + (total_len - 1));
                if (!CheckStatus(
                        api,
                        api->CreateTensorWithDataAsOrtValue(
                            state->mem_info, pos_ptr, static_cast<size_t>(step_seq) * sizeof(int64_t),
                            ids_shape, 2, ONNX_TENSOR_ELEMENT_DATA_TYPE_INT64, &pos_tensor),
                        err, sizeof(err), "causal position_ids tensor")) {
                    if (mask_tensor != nullptr) api->ReleaseValue(mask_tensor);
                    api->ReleaseValue(ids_tensor);
                    goto cleanup;
                }
            }

            in_vals[state->input_ids_idx] = ids_tensor;
            if (state->attention_mask_idx >= 0) in_vals[state->attention_mask_idx] = mask_tensor;
            if (state->position_ids_idx >= 0) in_vals[state->position_ids_idx] = pos_tensor;
            if (state->num_logits_to_keep_idx >= 0) in_vals[state->num_logits_to_keep_idx] = keep_tensor;
            for (size_t s = 0; s < slot_count; ++s) {
                in_vals[state->slots[s].input_index] = state_values[s];
            }

            memset(out_vals, 0, out_count * sizeof(OrtValue*));
            bool run_ok;
            {
                CausalActiveRunGuard guard(state);
                run_ok = CheckStatus(
                    api,
                    api->Run(
                        state->session,
                        state->run_options,
                        const_cast<const char* const*>(state->input_names),
                        in_vals,
                        in_count,
                        const_cast<const char* const*>(state->output_names),
                        out_count,
                        out_vals),
                    err, sizeof(err), "causal Run");
            }

            if (pos_tensor != nullptr) api->ReleaseValue(pos_tensor);
            if (mask_tensor != nullptr) api->ReleaseValue(mask_tensor);
            api->ReleaseValue(ids_tensor);

            if (!run_ok) {
                for (size_t i = 0; i < out_count; ++i) {
                    if (out_vals[i] != nullptr) api->ReleaseValue(out_vals[i]);
                }
                goto cleanup;
            }

            int64_t next_token = 0;
            OrtValue* logits = out_vals[state->logits_idx];
            bool ok = logits != nullptr && ComputeArgmaxAnyFloat(api, logits, &next_token, err, sizeof(err));

            memset(kept_flags, 0, out_count * sizeof(uint8_t));
            for (size_t s = 0; s < slot_count; ++s) {
                int out_idx = state->slots[s].output_index;
                OrtValue* next_state = out_vals[out_idx];
                if (next_state != nullptr) {
                    if (state_values[s] != nullptr && state_values[s] != next_state) {
                        api->ReleaseValue(state_values[s]);
                    }
                    state_values[s] = next_state;
                    kept_flags[out_idx] = 1;
                }
            }
            for (size_t i = 0; i < out_count; ++i) {
                if (kept_flags[i] == 0 && out_vals[i] != nullptr) {
                    api->ReleaseValue(out_vals[i]);
                }
            }

            if (!ok) {
                goto cleanup;
            }
            if (IsStopToken(next_token, stop_ids, stop_count)) {
                break;
            }
            generated[gen_count++] = next_token;
            current_token = next_token;
            total_len++;
        }

        result = env->NewLongArray(static_cast<jsize>(gen_count));
        if (result != nullptr && gen_count > 0) {
            env->SetLongArrayRegion(
                result,
                0,
                static_cast<jsize>(gen_count),
                reinterpret_cast<const jlong*>(generated));
        }
    }

cleanup:
    if (keep_tensor != nullptr) api->ReleaseValue(keep_tensor);
    if (state_values != nullptr) {
        for (size_t s = 0; s < slot_count; ++s) {
            if (state_values[s] != nullptr) api->ReleaseValue(state_values[s]);
        }
    }
    if (init_buffers != nullptr) {
        for (size_t s = 0; s < slot_count; ++s) {
            free(init_buffers[s]);
        }
    }

    free(generated);
    free(kept_flags);
    free(out_vals);
    free(in_vals);
    free(init_buffers);
    free(state_values);
    free(pos_ids);
    free(attn_mask);
    free(prompt_ids);
    free(stop_ids);
    return result;
}

extern "C" JNIEXPORT void JNICALL
Java_org_openwhisperflow_app_autocorrect_OrtCausalNative_nativeCancel(JNIEnv*, jclass, jlong handle) {
    auto* state = reinterpret_cast<CausalState*>(handle);
    if (state == nullptr) {
        return;
    }
    __atomic_store_n(&state->cancel_requested, 1, __ATOMIC_RELEASE);
    LockGuard lock(&state->cancel_mutex);
    if (state->active_run_options != nullptr) {
        OrtStatus* st = state->api->RunOptionsSetTerminate(state->active_run_options);
        if (st != nullptr) {
            state->api->ReleaseStatus(st);
        }
    }
}

extern "C" JNIEXPORT void JNICALL
Java_org_openwhisperflow_app_autocorrect_OrtCausalNative_nativeRelease(JNIEnv*, jclass, jlong handle) {
    auto* state = reinterpret_cast<CausalState*>(handle);
    if (state == nullptr) {
        return;
    }
    {
        LockGuard lock(&state->session_mutex);
        __atomic_store_n(&state->cancel_requested, 1, __ATOMIC_RELEASE);
    }
    DestroyCausalState(state);
}
