#include <jni.h>
#include <dlfcn.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

#include "onnxruntime_c_api.h"

typedef const OrtApiBase* (ORT_API_CALL *OrtGetApiBaseFn)(void);

typedef struct {
    const OrtApi* api;
    OrtEnv* env;
    OrtSessionOptions* opts;
    OrtSession* session;
    OrtMemoryInfo* mem_info;
    char* input0_name;
} AtdNanoHandle;

static void* g_ort_lib = NULL;
static const OrtApi* g_ort_api = NULL;

static const OrtApi* load_ort_api(char* err_buf, size_t err_len) {
    if (g_ort_api != NULL) return g_ort_api;
    if (g_ort_lib == NULL) {
        g_ort_lib = dlopen("libonnxruntime.so", RTLD_NOW | RTLD_GLOBAL);
        if (g_ort_lib == NULL) {
            const char* e = dlerror();
            snprintf(err_buf, err_len, "dlopen(libonnxruntime.so) failed: %s", e ? e : "unknown");
            return NULL;
        }
    }
    OrtGetApiBaseFn get_base = (OrtGetApiBaseFn)dlsym(g_ort_lib, "OrtGetApiBase");
    if (get_base == NULL) {
        const char* e = dlerror();
        snprintf(err_buf, err_len, "dlsym(OrtGetApiBase) failed: %s", e ? e : "unknown");
        return NULL;
    }
    const OrtApiBase* base = get_base();
    if (base == NULL) {
        snprintf(err_buf, err_len, "OrtGetApiBase returned NULL");
        return NULL;
    }
    const OrtApi* api = base->GetApi(ORT_API_VERSION);
    if (api == NULL) {
        snprintf(err_buf, err_len, "OrtApiBase->GetApi(%d) returned NULL", ORT_API_VERSION);
        return NULL;
    }
    g_ort_api = api;
    return g_ort_api;
}

static void throw_runtime(JNIEnv* env, const char* msg) {
    jclass cls = (*env)->FindClass(env, "java/lang/RuntimeException");
    if (cls != NULL) {
        (*env)->ThrowNew(env, cls, msg ? msg : "ONNX Runtime error");
    }
}

static int check_status(JNIEnv* env, const OrtApi* api, OrtStatus* st, const char* ctx) {
    if (st == NULL) return 1;
    const char* msg = api->GetErrorMessage(st);
    char buf[512];
    snprintf(buf, sizeof(buf), "%s: %s", ctx, msg ? msg : "unknown");
    api->ReleaseStatus(st);
    throw_runtime(env, buf);
    return 0;
}

static void free_handle(AtdNanoHandle* h) {
    if (h == NULL) return;
    if (h->api != NULL) {
        if (h->mem_info) h->api->ReleaseMemoryInfo(h->mem_info);
        if (h->session) h->api->ReleaseSession(h->session);
        if (h->opts) h->api->ReleaseSessionOptions(h->opts);
        if (h->env) h->api->ReleaseEnv(h->env);
    }
    free(h->input0_name);
    free(h);
}

JNIEXPORT jlong JNICALL
Java_com_atlas_bigmoe_voice_AtdNanoBridge_nativeCreate(
    JNIEnv* env,
    jclass clazz,
    jstring modelPath,
    jint intraOpThreads
) {
    (void)clazz;
    char err_buf[256] = {0};
    const OrtApi* api = load_ort_api(err_buf, sizeof(err_buf));
    if (api == NULL) {
        throw_runtime(env, err_buf);
        return 0;
    }

    const char* path = (*env)->GetStringUTFChars(env, modelPath, NULL);
    if (path == NULL) return 0;

    AtdNanoHandle* h = (AtdNanoHandle*)calloc(1, sizeof(AtdNanoHandle));
    if (h == NULL) {
        (*env)->ReleaseStringUTFChars(env, modelPath, path);
        throw_runtime(env, "Out of memory allocating AtdNanoHandle");
        return 0;
    }
    h->api = api;

    if (!check_status(env, api, api->CreateEnv(ORT_LOGGING_LEVEL_WARNING, "atd_nano", &h->env), "CreateEnv")) {
        (*env)->ReleaseStringUTFChars(env, modelPath, path);
        free_handle(h);
        return 0;
    }
    if (!check_status(env, api, api->CreateSessionOptions(&h->opts), "CreateSessionOptions")) {
        (*env)->ReleaseStringUTFChars(env, modelPath, path);
        free_handle(h);
        return 0;
    }
    int threads = intraOpThreads > 0 ? intraOpThreads : 2;
    if (!check_status(env, api, api->SetIntraOpNumThreads(h->opts, threads), "SetIntraOpNumThreads") ||
        !check_status(env, api, api->SetInterOpNumThreads(h->opts, 1), "SetInterOpNumThreads") ||
        !check_status(env, api, api->SetSessionExecutionMode(h->opts, ORT_SEQUENTIAL), "SetSessionExecutionMode") ||
        !check_status(env, api, api->SetSessionGraphOptimizationLevel(h->opts, ORT_ENABLE_ALL), "SetSessionGraphOptimizationLevel")) {
        (*env)->ReleaseStringUTFChars(env, modelPath, path);
        free_handle(h);
        return 0;
    }

    OrtStatus* st = api->CreateSession(h->env, path, h->opts, &h->session);
    (*env)->ReleaseStringUTFChars(env, modelPath, path);
    if (!check_status(env, api, st, "CreateSession")) {
        free_handle(h);
        return 0;
    }

    if (!check_status(env, api,
            api->CreateCpuMemoryInfo(OrtArenaAllocator, OrtMemTypeDefault, &h->mem_info),
            "CreateCpuMemoryInfo")) {
        free_handle(h);
        return 0;
    }

    OrtAllocator* alloc = NULL;
    if (!check_status(env, api, api->GetAllocatorWithDefaultOptions(&alloc), "GetAllocator")) {
        free_handle(h);
        return 0;
    }
    char* name0 = NULL;
    if (!check_status(env, api, api->SessionGetInputName(h->session, 0, alloc, &name0), "SessionGetInputName")) {
        free_handle(h);
        return 0;
    }
    h->input0_name = strdup(name0 ? name0 : "input_features");
    if (name0) {
        OrtStatus* fst = api->AllocatorFree(alloc, name0);
        if (fst != NULL) api->ReleaseStatus(fst);
    }

    return (jlong)(intptr_t)h;
}

JNIEXPORT void JNICALL
Java_com_atlas_bigmoe_voice_AtdNanoBridge_nativeDestroy(
    JNIEnv* env,
    jclass clazz,
    jlong handle
) {
    (void)env;
    (void)clazz;
    if (handle == 0) return;
    free_handle((AtdNanoHandle*)(intptr_t)handle);
}

JNIEXPORT jboolean JNICALL
Java_com_atlas_bigmoe_voice_AtdNanoBridge_nativeRun(
    JNIEnv* env,
    jclass clazz,
    jlong handle,
    jfloatArray melArr,
    jfloatArray botArr,
    jfloatArray auxArr,
    jfloatArray hiddenArr,
    jfloatArray m0Arr,
    jfloatArray m1Arr,
    jfloatArray m2Arr,
    jfloatArray logitsOut
) {
    (void)clazz;
    if (handle == 0) {
        throw_runtime(env, "ATD-Nano handle is closed");
        return JNI_FALSE;
    }
    AtdNanoHandle* h = (AtdNanoHandle*)(intptr_t)handle;
    const OrtApi* api = h->api;

    jfloat* mel = (*env)->GetFloatArrayElements(env, melArr, NULL);
    jfloat* bot = (*env)->GetFloatArrayElements(env, botArr, NULL);
    jfloat* aux = (*env)->GetFloatArrayElements(env, auxArr, NULL);
    jfloat* hid = (*env)->GetFloatArrayElements(env, hiddenArr, NULL);
    jfloat* m0  = (*env)->GetFloatArrayElements(env, m0Arr, NULL);
    jfloat* m1  = (*env)->GetFloatArrayElements(env, m1Arr, NULL);
    jfloat* m2  = (*env)->GetFloatArrayElements(env, m2Arr, NULL);

    if (!mel || !bot || !aux || !hid || !m0 || !m1 || !m2) {
        if (mel) (*env)->ReleaseFloatArrayElements(env, melArr, mel, JNI_ABORT);
        if (bot) (*env)->ReleaseFloatArrayElements(env, botArr, bot, JNI_ABORT);
        if (aux) (*env)->ReleaseFloatArrayElements(env, auxArr, aux, JNI_ABORT);
        if (hid) (*env)->ReleaseFloatArrayElements(env, hiddenArr, hid, JNI_ABORT);
        if (m0)  (*env)->ReleaseFloatArrayElements(env, m0Arr, m0, JNI_ABORT);
        if (m1)  (*env)->ReleaseFloatArrayElements(env, m1Arr, m1, JNI_ABORT);
        if (m2)  (*env)->ReleaseFloatArrayElements(env, m2Arr, m2, JNI_ABORT);
        throw_runtime(env, "Failed to pin input float arrays");
        return JNI_FALSE;
    }

    int64_t mel_shape[3] = {1, 80, 800};
    int64_t bot_shape[3] = {1, 1, 4};
    int64_t aux_shape[3] = {1, 1, 16};
    int64_t hid_shape[3] = {1, 1, 256};
    int64_t mem_shape[2] = {1, 64};

    OrtValue* inputs[7] = {NULL};
    OrtValue* outputs[5] = {NULL};
    int ok = 1;

    ok = ok && check_status(env, api, api->CreateTensorWithDataAsOrtValue(h->mem_info, mel, 80 * 800 * sizeof(float), mel_shape, 3, ONNX_TENSOR_ELEMENT_DATA_TYPE_FLOAT, &inputs[0]), "tensor mel");
    ok = ok && check_status(env, api, api->CreateTensorWithDataAsOrtValue(h->mem_info, bot, 4 * sizeof(float), bot_shape, 3, ONNX_TENSOR_ELEMENT_DATA_TYPE_FLOAT, &inputs[1]), "tensor bot");
    ok = ok && check_status(env, api, api->CreateTensorWithDataAsOrtValue(h->mem_info, aux, 16 * sizeof(float), aux_shape, 3, ONNX_TENSOR_ELEMENT_DATA_TYPE_FLOAT, &inputs[2]), "tensor aux");
    ok = ok && check_status(env, api, api->CreateTensorWithDataAsOrtValue(h->mem_info, hid, 256 * sizeof(float), hid_shape, 3, ONNX_TENSOR_ELEMENT_DATA_TYPE_FLOAT, &inputs[3]), "tensor h_in");
    ok = ok && check_status(env, api, api->CreateTensorWithDataAsOrtValue(h->mem_info, m0, 64 * sizeof(float), mem_shape, 2, ONNX_TENSOR_ELEMENT_DATA_TYPE_FLOAT, &inputs[4]), "tensor m0_in");
    ok = ok && check_status(env, api, api->CreateTensorWithDataAsOrtValue(h->mem_info, m1, 64 * sizeof(float), mem_shape, 2, ONNX_TENSOR_ELEMENT_DATA_TYPE_FLOAT, &inputs[5]), "tensor m1_in");
    ok = ok && check_status(env, api, api->CreateTensorWithDataAsOrtValue(h->mem_info, m2, 64 * sizeof(float), mem_shape, 2, ONNX_TENSOR_ELEMENT_DATA_TYPE_FLOAT, &inputs[6]), "tensor m2_in");

    const char* in_names[7] = {
        h->input0_name, "bot_features", "aux", "h_in", "m0_in", "m1_in", "m2_in"
    };
    const char* out_names[5] = {
        "ev_logits", "h_out", "m0_out", "m1_out", "m2_out"
    };

    if (ok) {
        ok = check_status(env, api,
            api->Run(h->session, NULL, in_names, (const OrtValue* const*)inputs, 7, out_names, 5, outputs),
            "Run");
    }

    if (ok) {
        float* ev_p = NULL;
        float* h_p = NULL;
        float* m0_p = NULL;
        float* m1_p = NULL;
        float* m2_p = NULL;
        ok = ok && check_status(env, api, api->GetTensorMutableData(outputs[0], (void**)&ev_p), "ev_logits");
        ok = ok && check_status(env, api, api->GetTensorMutableData(outputs[1], (void**)&h_p), "h_out");
        ok = ok && check_status(env, api, api->GetTensorMutableData(outputs[2], (void**)&m0_p), "m0_out");
        ok = ok && check_status(env, api, api->GetTensorMutableData(outputs[3], (void**)&m1_p), "m1_out");
        ok = ok && check_status(env, api, api->GetTensorMutableData(outputs[4], (void**)&m2_p), "m2_out");
        if (ok) {
            (*env)->SetFloatArrayRegion(env, logitsOut, 0, 8, ev_p);
            memcpy(hid, h_p, 256 * sizeof(float));
            memcpy(m0, m0_p, 64 * sizeof(float));
            memcpy(m1, m1_p, 64 * sizeof(float));
            memcpy(m2, m2_p, 64 * sizeof(float));
        }
    }

    for (int i = 0; i < 7; i++) {
        if (inputs[i]) api->ReleaseValue(inputs[i]);
    }
    for (int i = 0; i < 5; i++) {
        if (outputs[i]) api->ReleaseValue(outputs[i]);
    }

    (*env)->ReleaseFloatArrayElements(env, melArr, mel, JNI_ABORT);
    (*env)->ReleaseFloatArrayElements(env, botArr, bot, JNI_ABORT);
    (*env)->ReleaseFloatArrayElements(env, auxArr, aux, JNI_ABORT);
    (*env)->ReleaseFloatArrayElements(env, hiddenArr, hid, ok ? 0 : JNI_ABORT);
    (*env)->ReleaseFloatArrayElements(env, m0Arr, m0, ok ? 0 : JNI_ABORT);
    (*env)->ReleaseFloatArrayElements(env, m1Arr, m1, ok ? 0 : JNI_ABORT);
    (*env)->ReleaseFloatArrayElements(env, m2Arr, m2, ok ? 0 : JNI_ABORT);

    return ok ? JNI_TRUE : JNI_FALSE;
}
