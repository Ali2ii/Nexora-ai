#include <jni.h>
#include <android/log.h>
#include "llama.h"
#include "ggml-backend.h"

#include <algorithm>
#include <atomic>
#include <chrono>
#include <cmath>
#include <cstdint>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <exception>
#include <memory>
#include <mutex>
#include <sstream>
#include <string>
#include <vector>

#define LOG_TAG "NexoraLlamaJni"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

namespace {

std::once_flag g_backendInitFlag;
std::mutex g_logCaptureMutex;
int32_t g_lastOffloadedLayers = 0;
int32_t g_lastOffloadTotalLayers = 0;
std::string g_lastOffloadDevice;
std::string g_lastErrorLog;
std::string g_lastVulkanErrorLog;

void appendBoundedLog(std::string& dst, const char* text, size_t maxLen = 1024) {
    if (!text || text[0] == '\0') return;
    std::string clean(text);
    while (!clean.empty() && (clean.back() == '\n' || clean.back() == '\r')) {
        clean.pop_back();
    }
    if (clean.empty()) return;
    if (!dst.empty()) dst += " | ";
    dst += clean;
    if (dst.size() > maxLen) {
        dst = dst.substr(dst.size() - maxLen);
    }
}

bool isVulkanLogLine(const char* text) {
    if (!text) return false;
    return std::strstr(text, "ggml_vulkan") != nullptr ||
           std::strstr(text, "Vulkan") != nullptr ||
           std::strstr(text, "vulkan") != nullptr ||
           std::strstr(text, "vk::") != nullptr ||
           std::strstr(text, "VK_") != nullptr ||
           std::strstr(text, "shader") != nullptr ||
           std::strstr(text, "OutOfDeviceMemory") != nullptr ||
           std::strstr(text, "DeviceLost") != nullptr;
}

void nexoraLlamaLogCallback(enum ggml_log_level level, const char* text, void*) {
    if (!text) return;
    if (level == GGML_LOG_LEVEL_ERROR) {
        LOGE("%s", text);
        std::lock_guard<std::mutex> lk(g_logCaptureMutex);
        appendBoundedLog(g_lastErrorLog, text);
        if (isVulkanLogLine(text)) {
            appendBoundedLog(g_lastVulkanErrorLog, text);
        }
    } else if (level == GGML_LOG_LEVEL_WARN) {
        LOGW("%s", text);
        if (isVulkanLogLine(text)) {
            std::lock_guard<std::mutex> lk(g_logCaptureMutex);
            appendBoundedLog(g_lastVulkanErrorLog, text);
        }
    } else if (level == GGML_LOG_LEVEL_INFO) {
        LOGI("%s", text);
    }

    // Parse llama.cpp's real offload report: "offloaded X/Y layers to GPU"
    const char* offloadedPos = std::strstr(text, "offloaded ");
    if (offloadedPos) {
        int offloaded = 0;
        int total = 0;
        if (std::sscanf(offloadedPos, "offloaded %d/%d layers to GPU", &offloaded, &total) == 2) {
            std::lock_guard<std::mutex> lk(g_logCaptureMutex);
            g_lastOffloadedLayers = offloaded;
            g_lastOffloadTotalLayers = total;
        }
    }
    // Capture Vulkan device name if logged during buffer assignment
    const char* vkPos = std::strstr(text, "Vulkan0");
    if (vkPos) {
        std::lock_guard<std::mutex> lk(g_logCaptureMutex);
        if (g_lastOffloadDevice.empty()) {
            g_lastOffloadDevice = "Vulkan0";
        }
    }
}

void clearCapturedErrorLogs() {
    std::lock_guard<std::mutex> lk(g_logCaptureMutex);
    g_lastErrorLog.clear();
    g_lastVulkanErrorLog.clear();
}

std::string getBestCapturedError(const std::string& fallback) {
    std::lock_guard<std::mutex> lk(g_logCaptureMutex);
    if (!g_lastVulkanErrorLog.empty()) return g_lastVulkanErrorLog;
    if (!g_lastErrorLog.empty()) return g_lastErrorLog;
    return fallback;
}

void ensureBackendInitialized() {
    std::call_once(g_backendInitFlag, []() {
        // Mali-G615 MC6 (Vulkan 1.3.247) supports fp16/int8 and 16bit/8bitStorage but
        // reports coopMatrix=false. Never require VK_KHR_cooperative_matrix and disable
        // optional desktop/NV coopmat2 extensions that mobile Mali drivers do not implement.
        setenv("GGML_VK_DISABLE_COOPMAT2", "1", 0);
        setenv("GGML_VK_DISABLE_COOPMAT_MAINTENANCE1", "1", 0);
        setenv("GGML_VK_DISABLE_COOPMAT2_DECODE_VECTOR", "1", 0);
        llama_log_set(nexoraLlamaLogCallback, nullptr);
        try {
            llama_backend_init();
            LOGI("llama.cpp backend initialized (version=%s, gpu_offload=%d, requires_coopmat=0)",
                 llama_version(), llama_supports_gpu_offload() ? 1 : 0);
        } catch (const std::exception& e) {
            LOGE("llama_backend_init threw exception: %s", e.what());
            std::lock_guard<std::mutex> lk(g_logCaptureMutex);
            appendBoundedLog(g_lastVulkanErrorLog, e.what());
        } catch (...) {
            LOGE("llama_backend_init threw unknown exception");
            std::lock_guard<std::mutex> lk(g_logCaptureMutex);
            appendBoundedLog(g_lastVulkanErrorLog, "Unknown C++ exception during llama_backend_init");
        }
    });
}

std::string jsonEscape(const std::string& input) {
    std::string out;
    out.reserve(input.size() + 8);
    for (unsigned char c : input) {
        switch (c) {
            case '\"': out += "\\\""; break;
            case '\\': out += "\\\\"; break;
            case '\b': out += "\\b"; break;
            case '\f': out += "\\f"; break;
            case '\n': out += "\\n"; break;
            case '\r': out += "\\r"; break;
            case '\t': out += "\\t"; break;
            default:
                if (c < 0x20) {
                    out += ' ';
                } else {
                    out += static_cast<char>(c);
                }
        }
    }
    return out;
}

std::string getMetaStr(const llama_model* model, const char* key) {
    char buf[512] = {0};
    int32_t len = llama_model_meta_val_str(model, key, buf, sizeof(buf));
    if (len < 0) return "";
    return std::string(buf);
}

bool isValidUtf8Complete(const std::string& s) {
    size_t i = 0;
    const size_t n = s.size();
    while (i < n) {
        unsigned char c = static_cast<unsigned char>(s[i]);
        size_t need = 0;
        if ((c & 0x80) == 0x00) need = 1;
        else if ((c & 0xE0) == 0xC0) need = 2;
        else if ((c & 0xF0) == 0xE0) need = 3;
        else if ((c & 0xF8) == 0xF0) need = 4;
        else return true; // Invalid leading byte: flush rather than stalling forever
        if (i + need > n) return false;
        i += need;
    }
    return true;
}

struct LlamaSession {
    llama_model* model = nullptr;
    llama_context* ctx = nullptr;
    const llama_vocab* vocab = nullptr;
    std::mutex mutex;
    std::atomic<bool> cancelFlag{false};

    bool embeddingMode = false;
    bool hasEncoder = false;
    bool hasDecoder = true;
    int32_t requestedGpuLayers = 0;
    int32_t actualOffloadedLayers = 0;
    int32_t totalLayers = 0;
    int32_t nCtx = 2048;
    int32_t nThreads = 4;
    int32_t nEmbd = 0;
    std::string gpuDeviceName;
    std::string architecture;
    std::string modelName;
    std::string quantization;
    bool supportsThinking = false;

    ~LlamaSession() {
        if (ctx) {
            llama_free(ctx);
            ctx = nullptr;
        }
        if (model) {
            llama_model_free(model);
            model = nullptr;
        }
    }
};

bool abortCallback(void* data) {
    auto* flag = static_cast<std::atomic<bool>*>(data);
    return flag && flag->load(std::memory_order_relaxed);
}

std::string detectPrimaryGpuDeviceName() {
    const size_t devCount = ggml_backend_dev_count();
    for (size_t i = 0; i < devCount; ++i) {
        ggml_backend_dev_t dev = ggml_backend_dev_get(i);
        if (!dev) continue;
        enum ggml_backend_dev_type dtype = ggml_backend_dev_type(dev);
        if (dtype == GGML_BACKEND_DEVICE_TYPE_GPU || dtype == GGML_BACKEND_DEVICE_TYPE_IGPU) {
            const char* desc = ggml_backend_dev_description(dev);
            const char* name = ggml_backend_dev_name(dev);
            if (desc && std::strlen(desc) > 0) return std::string(desc);
            if (name && std::strlen(name) > 0) return std::string(name);
        }
    }
    return "";
}

std::vector<llama_token> tokenizeString(const llama_vocab* vocab, const std::string& text, bool addSpecial, bool parseSpecial) {
    int32_t cap = static_cast<int32_t>(text.size()) + 32;
    std::vector<llama_token> tokens(cap);
    int32_t n = llama_tokenize(vocab, text.c_str(), static_cast<int32_t>(text.size()), tokens.data(), cap, addSpecial, parseSpecial);
    if (n < 0) {
        tokens.resize(static_cast<size_t>(-n));
        n = llama_tokenize(vocab, text.c_str(), static_cast<int32_t>(text.size()), tokens.data(), static_cast<int32_t>(tokens.size()), addSpecial, parseSpecial);
    }
    if (n < 0) return {};
    tokens.resize(static_cast<size_t>(n));
    return tokens;
}

std::string formatPromptWithTemplate(
        const llama_model* model,
        const std::string& systemPrompt,
        const std::string& userPrompt) {
    const char* tmpl = llama_model_chat_template(model, nullptr);
    if (!tmpl || std::strlen(tmpl) == 0) {
        if (systemPrompt.empty()) return userPrompt;
        return systemPrompt + "\n\n" + userPrompt;
    }

    std::vector<llama_chat_message> msgs;
    if (!systemPrompt.empty()) {
        msgs.push_back({"system", systemPrompt.c_str()});
    }
    msgs.push_back({"user", userPrompt.c_str()});

    int32_t bufSize = static_cast<int32_t>((systemPrompt.size() + userPrompt.size()) * 2 + 256);
    std::vector<char> buf(static_cast<size_t>(bufSize));
    int32_t written = llama_chat_apply_template(tmpl, msgs.data(), msgs.size(), true, buf.data(), bufSize);
    if (written > bufSize) {
        buf.resize(static_cast<size_t>(written + 16));
        written = llama_chat_apply_template(tmpl, msgs.data(), msgs.size(), true, buf.data(), static_cast<int32_t>(buf.size()));
    }
    if (written > 0) {
        return std::string(buf.data(), static_cast<size_t>(written));
    }
    if (systemPrompt.empty()) return userPrompt;
    return systemPrompt + "\n\n" + userPrompt;
}

} // namespace

extern "C" {

JNIEXPORT jstring JNICALL
Java_com_example_nexora_inference_NativeLlamaBridge_nativeGetCapabilities(JNIEnv* env, jobject) {
    try {
        ensureBackendInitialized();

        const bool gpuOffload = llama_supports_gpu_offload();
        const size_t devCount = ggml_backend_dev_count();

        int vulkanDevices = 0;
        std::ostringstream devsJson;
        devsJson << "[";
        bool first = true;
        for (size_t i = 0; i < devCount; ++i) {
            ggml_backend_dev_t dev = ggml_backend_dev_get(i);
            if (!dev) continue;
            ggml_backend_dev_props props{};
            ggml_backend_dev_get_props(dev, &props);

            const char* typeStr = "CPU";
            switch (props.type) {
                case GGML_BACKEND_DEVICE_TYPE_GPU: typeStr = "GPU"; break;
                case GGML_BACKEND_DEVICE_TYPE_IGPU: typeStr = "IGPU"; break;
                case GGML_BACKEND_DEVICE_TYPE_ACCEL: typeStr = "ACCEL"; break;
                case GGML_BACKEND_DEVICE_TYPE_META: typeStr = "META"; break;
                default: typeStr = "CPU"; break;
            }
            if (props.type == GGML_BACKEND_DEVICE_TYPE_GPU || props.type == GGML_BACKEND_DEVICE_TYPE_IGPU) {
                vulkanDevices++;
            }
            if (!first) devsJson << ",";
            first = false;
            devsJson << "{"
                     << "\"name\":\"" << jsonEscape(props.name ? props.name : "") << "\","
                     << "\"description\":\"" << jsonEscape(props.description ? props.description : "") << "\","
                     << "\"type\":\"" << typeStr << "\","
                     << "\"memoryFreeBytes\":" << static_cast<uint64_t>(props.memory_free) << ","
                     << "\"memoryTotalBytes\":" << static_cast<uint64_t>(props.memory_total)
                     << "}";
        }
        devsJson << "]";

        std::ostringstream out;
        out << "{"
            << "\"version\":\"" << jsonEscape(llama_version() ? llama_version() : "unknown") << "\","
            << "\"compiledWithVulkan\":" << (NEXORA_HAS_VULKAN ? "true" : "false") << ","
            << "\"supportsGpuOffload\":" << (gpuOffload ? "true" : "false") << ","
            << "\"requiresCoopMatrix\":false,"
            << "\"supportsMmap\":" << (llama_supports_mmap() ? "true" : "false") << ","
            << "\"vulkanDeviceCount\":" << vulkanDevices << ","
            << "\"primaryGpuName\":\"" << jsonEscape(detectPrimaryGpuDeviceName()) << "\","
            << "\"systemInfo\":\"" << jsonEscape(llama_print_system_info() ? llama_print_system_info() : "") << "\","
            << "\"devices\":" << devsJson.str()
            << "}";

        return env->NewStringUTF(out.str().c_str());
    } catch (const std::exception& e) {
        std::ostringstream out;
        out << "{\"version\":\"error\",\"compiledWithVulkan\":" << (NEXORA_HAS_VULKAN ? "true" : "false")
            << ",\"supportsGpuOffload\":false,\"requiresCoopMatrix\":false,\"supportsMmap\":false,\"vulkanDeviceCount\":0,"
            << "\"primaryGpuName\":\"\",\"systemInfo\":\"" << jsonEscape(e.what()) << "\",\"devices\":[]}";
        return env->NewStringUTF(out.str().c_str());
    } catch (...) {
        return env->NewStringUTF("{\"version\":\"error\",\"compiledWithVulkan\":false,\"supportsGpuOffload\":false,\"requiresCoopMatrix\":false,\"supportsMmap\":false,\"vulkanDeviceCount\":0,\"primaryGpuName\":\"\",\"systemInfo\":\"Unknown native error\",\"devices\":[]}");
    }
}

JNIEXPORT jstring JNICALL
Java_com_example_nexora_inference_NativeLlamaBridge_nativeLoadModel(
        JNIEnv* env,
        jobject,
        jstring jModelPath,
        jint nCtx,
        jint nThreads,
        jint nGpuLayers,
        jboolean useMmap,
        jboolean embeddingMode) {
    try {
        ensureBackendInitialized();

        const char* pathChars = env->GetStringUTFChars(jModelPath, nullptr);
        std::string modelPath = pathChars ? pathChars : "";
        env->ReleaseStringUTFChars(jModelPath, pathChars);

        if (modelPath.empty()) {
            return env->NewStringUTF("{\"ok\":false,\"vulkanError\":false,\"error\":\"Model file path is empty\"}");
        }

        auto startTime = std::chrono::steady_clock::now();

        {
            std::lock_guard<std::mutex> lk(g_logCaptureMutex);
            g_lastOffloadedLayers = 0;
            g_lastOffloadTotalLayers = 0;
            g_lastOffloadDevice.clear();
            g_lastErrorLog.clear();
            g_lastVulkanErrorLog.clear();
        }

        llama_model_params mparams = llama_model_default_params();
        mparams.n_gpu_layers = nGpuLayers;
        mparams.load_mode = useMmap ? LLAMA_LOAD_MODE_MMAP : LLAMA_LOAD_MODE_NONE;

        llama_model* model = llama_model_load_from_file(modelPath.c_str(), mparams);
        if (!model) {
            const std::string errDetail = getBestCapturedError(
                "llama_model_load_from_file returned null (check GGUF integrity, Vulkan driver, or available RAM)"
            );
            const bool isVkErr = (nGpuLayers != 0);
            std::ostringstream err;
            err << "{\"ok\":false,\"vulkanError\":" << (isVkErr ? "true" : "false")
                << ",\"error\":\"" << jsonEscape(errDetail) << "\"}";
            return env->NewStringUTF(err.str().c_str());
        }

        int32_t capturedOffloaded = 0;
        int32_t capturedTotal = 0;
        {
            std::lock_guard<std::mutex> lk(g_logCaptureMutex);
            capturedOffloaded = g_lastOffloadedLayers;
            capturedTotal = g_lastOffloadTotalLayers;
        }

        const int32_t totalLayers = llama_model_n_layer(model);
        const int32_t trainCtx = llama_model_n_ctx_train(model);
        const int32_t safeCtx = std::max(128, std::min(nCtx > 0 ? nCtx : 2048, trainCtx > 0 ? trainCtx : 32768));
        const int32_t safeThreads = std::max(1, std::min(nThreads > 0 ? nThreads : 4, 16));

        auto session = std::make_unique<LlamaSession>();
        session->model = model;
        session->vocab = llama_model_get_vocab(model);
        session->embeddingMode = (embeddingMode == JNI_TRUE);
        session->hasEncoder = llama_model_has_encoder(model);
        session->hasDecoder = llama_model_has_decoder(model);
        session->requestedGpuLayers = nGpuLayers;
        session->totalLayers = totalLayers;
        // Strictly report actual offloaded layers captured from llama.cpp (0 if CPU-only)
        session->actualOffloadedLayers = (nGpuLayers == 0) ? 0 : std::max(0, capturedOffloaded);
        session->nCtx = safeCtx;
        session->nThreads = safeThreads;
        session->nEmbd = llama_model_n_embd(model);
        session->gpuDeviceName = (session->actualOffloadedLayers > 0) ? detectPrimaryGpuDeviceName() : "";

        llama_context_params cparams = llama_context_default_params();
        cparams.n_ctx = static_cast<uint32_t>(safeCtx);
        cparams.n_batch = static_cast<uint32_t>(std::min(safeCtx, 512));
        cparams.n_ubatch = static_cast<uint32_t>(std::min(safeCtx, 256));
        cparams.n_threads = safeThreads;
        cparams.n_threads_batch = safeThreads;
        cparams.embeddings = session->embeddingMode;
        cparams.pooling_type = session->embeddingMode ? LLAMA_POOLING_TYPE_MEAN : LLAMA_POOLING_TYPE_UNSPECIFIED;
        cparams.offload_kqv = (session->actualOffloadedLayers > 0);
        cparams.flash_attn_type = LLAMA_FLASH_ATTN_TYPE_AUTO;
        cparams.abort_callback = abortCallback;
        cparams.abort_callback_data = &session->cancelFlag;

        llama_context* ctx = llama_init_from_model(model, cparams);
        if (!ctx) {
            const std::string errDetail = getBestCapturedError(
                "llama_init_from_model failed (Vulkan shader/OOM or context memory allocation error)"
            );
            const bool isVkErr = (nGpuLayers != 0 || session->actualOffloadedLayers > 0);
            std::ostringstream err;
            err << "{\"ok\":false,\"vulkanError\":" << (isVkErr ? "true" : "false")
                << ",\"error\":\"" << jsonEscape(errDetail) << "\"}";
            return env->NewStringUTF(err.str().c_str());
        }
        session->ctx = ctx;

        session->architecture = getMetaStr(model, "general.architecture");
        if (session->architecture.empty()) session->architecture = "unknown";
        session->modelName = getMetaStr(model, "general.name");
        const char* ftypeStr = llama_ftype_name(llama_model_ftype(model));
        session->quantization = ftypeStr ? ftypeStr : "UNKNOWN";

        const char* chatTmpl = llama_model_chat_template(model, nullptr);
        session->supportsThinking = (chatTmpl && std::strstr(chatTmpl, "<think>") != nullptr);

        auto endTime = std::chrono::steady_clock::now();
        long long loadMs = std::max(1LL, std::chrono::duration_cast<std::chrono::milliseconds>(endTime - startTime).count());

        int64_t handle = reinterpret_cast<int64_t>(session.release());
        auto* s = reinterpret_cast<LlamaSession*>(handle);

        std::ostringstream out;
        out << "{"
            << "\"ok\":true,"
            << "\"handle\":" << handle << ","
            << "\"loadTimeMs\":" << loadMs << ","
            << "\"architecture\":\"" << jsonEscape(s->architecture) << "\","
            << "\"modelName\":\"" << jsonEscape(s->modelName) << "\","
            << "\"quantization\":\"" << jsonEscape(s->quantization) << "\","
            << "\"nCtx\":" << llama_n_ctx(ctx) << ","
            << "\"nEmbd\":" << s->nEmbd << ","
            << "\"totalLayers\":" << s->totalLayers << ","
            << "\"offloadedLayers\":" << s->actualOffloadedLayers << ","
            << "\"offloadCapLayers\":" << (capturedTotal > 0 ? capturedTotal : s->totalLayers) << ","
            << "\"gpuDeviceName\":\"" << jsonEscape(s->gpuDeviceName) << "\","
            << "\"hasEncoder\":" << (s->hasEncoder ? "true" : "false") << ","
            << "\"hasDecoder\":" << (s->hasDecoder ? "true" : "false") << ","
            << "\"supportsThinking\":" << (s->supportsThinking ? "true" : "false")
            << "}";
        return env->NewStringUTF(out.str().c_str());
    } catch (const std::exception& e) {
        LOGE("nativeLoadModel caught C++ exception: %s", e.what());
        const bool isVkErr = (nGpuLayers != 0) || isVulkanLogLine(e.what());
        std::ostringstream err;
        err << "{\"ok\":false,\"vulkanError\":" << (isVkErr ? "true" : "false")
            << ",\"error\":\"" << jsonEscape(e.what()) << "\"}";
        return env->NewStringUTF(err.str().c_str());
    } catch (...) {
        LOGE("nativeLoadModel caught unknown C++ exception");
        const std::string detail = getBestCapturedError("Unknown native exception during model load");
        const bool isVkErr = (nGpuLayers != 0);
        std::ostringstream err;
        err << "{\"ok\":false,\"vulkanError\":" << (isVkErr ? "true" : "false")
            << ",\"error\":\"" << jsonEscape(detail) << "\"}";
        return env->NewStringUTF(err.str().c_str());
    }
}

JNIEXPORT void JNICALL
Java_com_example_nexora_inference_NativeLlamaBridge_nativeUnloadModel(JNIEnv*, jobject, jlong handle) {
    if (handle == 0) return;
    auto* session = reinterpret_cast<LlamaSession*>(handle);
    session->cancelFlag.store(true, std::memory_order_relaxed);
    {
        std::lock_guard<std::mutex> lk(session->mutex);
        // Ensure no active decode before freeing
    }
    delete session;
}

JNIEXPORT void JNICALL
Java_com_example_nexora_inference_NativeLlamaBridge_nativeCancel(JNIEnv*, jobject, jlong handle) {
    if (handle == 0) return;
    auto* session = reinterpret_cast<LlamaSession*>(handle);
    session->cancelFlag.store(true, std::memory_order_relaxed);
}

JNIEXPORT jstring JNICALL
Java_com_example_nexora_inference_NativeLlamaBridge_nativeGenerateStream(
        JNIEnv* env,
        jobject,
        jlong handle,
        jstring jPrompt,
        jstring jSystemPrompt,
        jint maxTokens,
        jfloat temperature,
        jfloat topP,
        jobjectArray jStopSeqs,
        jobject jCallback) {
    if (handle == 0) {
        return env->NewStringUTF("{\"ok\":false,\"vulkanError\":false,\"error\":\"No native model loaded\"}");
    }
    auto* session = reinterpret_cast<LlamaSession*>(handle);
    std::lock_guard<std::mutex> lk(session->mutex);
    const bool usingGpu = (session->actualOffloadedLayers > 0);

    try {
        if (!session->model || !session->ctx || !session->vocab) {
            return env->NewStringUTF("{\"ok\":false,\"vulkanError\":false,\"error\":\"Native llama context invalid\"}");
        }
        if (!session->hasDecoder) {
            return env->NewStringUTF("{\"ok\":false,\"vulkanError\":false,\"error\":\"This GGUF is an encoder-only embedding model; assign it as the Local RAG Embedding Model instead of chat generation\"}");
        }

        session->cancelFlag.store(false, std::memory_order_relaxed);
        clearCapturedErrorLogs();

        const char* promptChars = jPrompt ? env->GetStringUTFChars(jPrompt, nullptr) : nullptr;
        std::string userPrompt = promptChars ? promptChars : "";
        if (promptChars) env->ReleaseStringUTFChars(jPrompt, promptChars);

        const char* sysChars = jSystemPrompt ? env->GetStringUTFChars(jSystemPrompt, nullptr) : nullptr;
        std::string systemPrompt = sysChars ? sysChars : "";
        if (sysChars) env->ReleaseStringUTFChars(jSystemPrompt, sysChars);

        std::vector<std::string> stopSeqs;
        if (jStopSeqs) {
            jsize nStops = env->GetArrayLength(jStopSeqs);
            for (jsize i = 0; i < nStops; ++i) {
                auto jStr = static_cast<jstring>(env->GetObjectArrayElement(jStopSeqs, i));
                if (jStr) {
                    const char* s = env->GetStringUTFChars(jStr, nullptr);
                    if (s && std::strlen(s) > 0) stopSeqs.emplace_back(s);
                    if (s) env->ReleaseStringUTFChars(jStr, s);
                    env->DeleteLocalRef(jStr);
                }
            }
        }

        jmethodID onTokenMethod = nullptr;
        if (jCallback) {
            jclass cbClass = env->GetObjectClass(jCallback);
            if (cbClass) {
                onTokenMethod = env->GetMethodID(cbClass, "onToken", "(Ljava/lang/String;I)Z");
                env->DeleteLocalRef(cbClass);
            }
        }

        // Clear KV cache cleanly for each generation request
        llama_memory_t mem = llama_get_memory(session->ctx);
        if (mem) {
            llama_memory_clear(mem, true);
        }

        const std::string formattedPrompt = formatPromptWithTemplate(session->model, systemPrompt, userPrompt);
        std::vector<llama_token> promptTokens = tokenizeString(session->vocab, formattedPrompt, true, true);
        if (promptTokens.empty()) {
            return env->NewStringUTF("{\"ok\":false,\"vulkanError\":false,\"error\":\"Tokenization produced 0 tokens\"}");
        }

        const int32_t ctxCap = static_cast<int32_t>(llama_n_ctx(session->ctx));
        const int32_t maxPromptTokens = std::max(16, ctxCap - 32);
        if (static_cast<int32_t>(promptTokens.size()) > maxPromptTokens) {
            promptTokens.erase(promptTokens.begin(), promptTokens.end() - maxPromptTokens);
        }

        llama_batch_ext* batch = llama_batch_ext_init(session->ctx);
        if (!batch) {
            return env->NewStringUTF("{\"ok\":false,\"vulkanError\":false,\"error\":\"Failed to allocate llama_batch_ext\"}");
        }

        auto genStart = std::chrono::steady_clock::now();
        auto promptEvalStart = genStart;

        const int32_t batchCap = static_cast<int32_t>(llama_n_batch(session->ctx));
        const int32_t nPrompt = static_cast<int32_t>(promptTokens.size());
        int32_t pos = 0;
        int32_t decodeStatus = 0;

        while (pos < nPrompt) {
            if (session->cancelFlag.load(std::memory_order_relaxed)) {
                llama_batch_ext_free(batch);
                return env->NewStringUTF("{\"ok\":true,\"finishReason\":\"cancelled\",\"promptTokens\":0,\"generatedTokens\":0,\"promptEvalMs\":1,\"generationMs\":1,\"ttftMs\":1}");
            }
            llama_batch_ext_clear(batch);
            int32_t chunkEnd = std::min(nPrompt, pos + std::max(1, batchCap));
            for (int32_t i = pos; i < chunkEnd; ++i) {
                int32_t idx = llama_batch_ext_add_token(batch, 0, promptTokens[static_cast<size_t>(i)]);
                llama_pos p = i;
                llama_batch_ext_set_pos(batch, idx, &p);
                bool needLogits = (i == nPrompt - 1);
                llama_batch_ext_set_output_logits(batch, idx, needLogits);
            }
            decodeStatus = llama_process(session->ctx, LLAMA_PROCESS_TYPE_DECODE, batch);
            if (decodeStatus != 0) break;
            pos = chunkEnd;
        }

        if (decodeStatus != 0) {
            llama_batch_ext_free(batch);
            if (decodeStatus == 2 || session->cancelFlag.load(std::memory_order_relaxed)) {
                return env->NewStringUTF("{\"ok\":true,\"finishReason\":\"cancelled\",\"promptTokens\":0,\"generatedTokens\":0,\"promptEvalMs\":1,\"generationMs\":1,\"ttftMs\":1}");
            }
            const std::string fallbackErr = "llama_process failed during prompt evaluation (code " + std::to_string(decodeStatus) + ")";
            const std::string errDetail = getBestCapturedError(fallbackErr);
            std::ostringstream err;
            err << "{\"ok\":false,\"vulkanError\":" << (usingGpu ? "true" : "false")
                << ",\"error\":\"" << jsonEscape(errDetail) << "\"}";
            return env->NewStringUTF(err.str().c_str());
        }

        auto promptEvalEnd = std::chrono::steady_clock::now();
        long long promptEvalMs = std::max(1LL, std::chrono::duration_cast<std::chrono::milliseconds>(promptEvalEnd - promptEvalStart).count());

        // Build sampler chain
        llama_sampler_chain_params sparams = llama_sampler_chain_default_params();
        llama_sampler* sampler = llama_sampler_chain_init(sparams);
        if (temperature <= 0.01f) {
            llama_sampler_chain_add(sampler, llama_sampler_init_greedy());
        } else {
            llama_sampler_chain_add(sampler, llama_sampler_init_top_k(40));
            llama_sampler_chain_add(sampler, llama_sampler_init_top_p(std::clamp(topP, 0.05f, 1.0f), 1));
            llama_sampler_chain_add(sampler, llama_sampler_init_temp(std::clamp(temperature, 0.01f, 2.0f)));
            llama_sampler_chain_add(sampler, llama_sampler_init_dist(LLAMA_DEFAULT_SEED));
        }

        const int32_t maxNew = std::max(1, std::min(maxTokens, ctxCap - nPrompt - 1));
        int32_t generatedCount = 0;
        long long ttftMs = 0;
        auto decodeLoopStart = std::chrono::steady_clock::now();
        std::string finishReason = "length";
        std::string pendingUtf8;
        std::string rollingWindow;
        int32_t stepFailureCode = 0;

        for (int32_t step = 0; step < maxNew; ++step) {
            if (session->cancelFlag.load(std::memory_order_relaxed)) {
                finishReason = "cancelled";
                break;
            }

            llama_token nextTok = llama_sampler_sample(sampler, session->ctx, -1);
            if (llama_vocab_is_eog(session->vocab, nextTok)) {
                finishReason = "stop";
                break;
            }

            char pieceBuf[256];
            int32_t nBytes = llama_token_to_piece(session->vocab, nextTok, pieceBuf, sizeof(pieceBuf), 0, true);
            std::string piece;
            if (nBytes < 0) {
                std::vector<char> bigBuf(static_cast<size_t>(-nBytes));
                nBytes = llama_token_to_piece(session->vocab, nextTok, bigBuf.data(), static_cast<int32_t>(bigBuf.size()), 0, true);
                if (nBytes > 0) piece.assign(bigBuf.data(), static_cast<size_t>(nBytes));
            } else if (nBytes > 0) {
                piece.assign(pieceBuf, static_cast<size_t>(nBytes));
            }

            if (ttftMs == 0) {
                auto now = std::chrono::steady_clock::now();
                ttftMs = std::max(1LL, std::chrono::duration_cast<std::chrono::milliseconds>(now - genStart).count());
            }

            generatedCount++;
            pendingUtf8 += piece;
            if (isValidUtf8Complete(pendingUtf8) && !pendingUtf8.empty()) {
                rollingWindow += pendingUtf8;
                if (rollingWindow.size() > 96) {
                    rollingWindow.erase(0, rollingWindow.size() - 96);
                }

                if (jCallback && onTokenMethod) {
                    jstring jPiece = env->NewStringUTF(pendingUtf8.c_str());
                    if (jPiece) {
                        jboolean keepGoing = env->CallBooleanMethod(jCallback, onTokenMethod, jPiece, static_cast<jint>(nextTok));
                        env->DeleteLocalRef(jPiece);
                        if (env->ExceptionCheck()) {
                            env->ExceptionClear();
                            finishReason = "cancelled";
                            break;
                        }
                        if (!keepGoing) {
                            finishReason = "cancelled";
                            break;
                        }
                    }
                }
                pendingUtf8.clear();

                bool hitStop = false;
                for (const auto& stop : stopSeqs) {
                    if (rollingWindow.size() >= stop.size() &&
                        rollingWindow.compare(rollingWindow.size() - stop.size(), stop.size(), stop) == 0) {
                        hitStop = true;
                        break;
                    }
                }
                if (hitStop) {
                    finishReason = "stop";
                    break;
                }
            }

            // Feed sampled token back into KV cache for next step
            llama_batch_ext_clear(batch);
            int32_t idx = llama_batch_ext_add_token(batch, 0, nextTok);
            llama_pos p = pos++;
            llama_batch_ext_set_pos(batch, idx, &p);
            llama_batch_ext_set_output_logits(batch, idx, true);
            int32_t stepRes = llama_process(session->ctx, LLAMA_PROCESS_TYPE_DECODE, batch);
            if (stepRes != 0) {
                if (stepRes == 2 || session->cancelFlag.load(std::memory_order_relaxed)) {
                    finishReason = "cancelled";
                } else {
                    finishReason = "error";
                    stepFailureCode = stepRes;
                }
                break;
            }
        }

        auto decodeEnd = std::chrono::steady_clock::now();
        long long genMs = std::max(1LL, std::chrono::duration_cast<std::chrono::milliseconds>(decodeEnd - decodeLoopStart).count());

        llama_sampler_free(sampler);
        llama_batch_ext_free(batch);

        if (finishReason == "error") {
            const std::string fallbackErr = "llama_process failed during token decode (code " + std::to_string(stepFailureCode) + ")";
            const std::string errDetail = getBestCapturedError(fallbackErr);
            std::ostringstream err;
            err << "{\"ok\":false,\"vulkanError\":" << (usingGpu ? "true" : "false")
                << ",\"generatedTokens\":" << generatedCount
                << ",\"error\":\"" << jsonEscape(errDetail) << "\"}";
            return env->NewStringUTF(err.str().c_str());
        }

        std::ostringstream out;
        out << "{"
            << "\"ok\":true,"
            << "\"finishReason\":\"" << jsonEscape(finishReason) << "\","
            << "\"promptTokens\":" << nPrompt << ","
            << "\"generatedTokens\":" << generatedCount << ","
            << "\"promptEvalMs\":" << promptEvalMs << ","
            << "\"generationMs\":" << genMs << ","
            << "\"ttftMs\":" << (ttftMs > 0 ? ttftMs : promptEvalMs) << ","
            << "\"contextUsed\":" << pos << ","
            << "\"contextCapacity\":" << ctxCap << ","
            << "\"offloadedLayers\":" << session->actualOffloadedLayers << ","
            << "\"totalLayers\":" << session->totalLayers << ","
            << "\"gpuDeviceName\":\"" << jsonEscape(session->gpuDeviceName) << "\""
            << "}";
        return env->NewStringUTF(out.str().c_str());
    } catch (const std::exception& e) {
        LOGE("nativeGenerateStream caught C++ exception: %s", e.what());
        const bool isVkErr = usingGpu || isVulkanLogLine(e.what());
        std::ostringstream err;
        err << "{\"ok\":false,\"vulkanError\":" << (isVkErr ? "true" : "false")
            << ",\"error\":\"" << jsonEscape(e.what()) << "\"}";
        return env->NewStringUTF(err.str().c_str());
    } catch (...) {
        LOGE("nativeGenerateStream caught unknown C++ exception");
        const std::string detail = getBestCapturedError("Unknown native exception during token generation");
        std::ostringstream err;
        err << "{\"ok\":false,\"vulkanError\":" << (usingGpu ? "true" : "false")
            << ",\"error\":\"" << jsonEscape(detail) << "\"}";
        return env->NewStringUTF(err.str().c_str());
    }
}

JNIEXPORT jfloatArray JNICALL
Java_com_example_nexora_inference_NativeLlamaBridge_nativeComputeEmbedding(
        JNIEnv* env,
        jobject,
        jlong handle,
        jstring jText) {
    if (handle == 0 || !jText) return nullptr;
    auto* session = reinterpret_cast<LlamaSession*>(handle);
    std::lock_guard<std::mutex> lk(session->mutex);
    try {
        if (!session->model || !session->ctx || !session->vocab) return nullptr;

        const char* chars = env->GetStringUTFChars(jText, nullptr);
        std::string text = chars ? chars : "";
        env->ReleaseStringUTFChars(jText, chars);
        if (text.empty()) return nullptr;

        llama_memory_t mem = llama_get_memory(session->ctx);
        if (mem) llama_memory_clear(mem, true);

        std::vector<llama_token> tokens = tokenizeString(session->vocab, text, true, true);
        if (tokens.empty()) return nullptr;

        const int32_t maxTokens = std::min(static_cast<int32_t>(llama_n_ctx(session->ctx)),
                                           static_cast<int32_t>(llama_n_batch(session->ctx)));
        if (static_cast<int32_t>(tokens.size()) > maxTokens) {
            tokens.resize(static_cast<size_t>(maxTokens));
        }

        llama_batch_ext* batch = llama_batch_ext_init(session->ctx);
        if (!batch) return nullptr;

        for (size_t i = 0; i < tokens.size(); ++i) {
            int32_t idx = llama_batch_ext_add_token(batch, 0, tokens[i]);
            llama_pos p = static_cast<llama_pos>(i);
            llama_batch_ext_set_pos(batch, idx, &p);
            llama_batch_ext_set_output_embd(batch, idx, true);
        }

        enum llama_process_type procType = (session->hasEncoder && !session->hasDecoder)
            ? LLAMA_PROCESS_TYPE_ENCODE
            : LLAMA_PROCESS_TYPE_DECODE;

        int32_t rc = llama_process(session->ctx, procType, batch);
        llama_batch_ext_free(batch);
        if (rc != 0) return nullptr;

        const int32_t nEmbd = session->nEmbd;
        if (nEmbd <= 0) return nullptr;

        const float* rawEmb = llama_get_embeddings_seq(session->ctx, 0);
        if (!rawEmb) {
            rawEmb = llama_get_embeddings_ith(session->ctx, -1);
        }
        if (!rawEmb) {
            rawEmb = llama_get_embeddings(session->ctx);
        }
        if (!rawEmb) return nullptr;

        // L2 normalize embedding vector
        std::vector<float> normEmb(static_cast<size_t>(nEmbd));
        double normSq = 0.0;
        for (int32_t i = 0; i < nEmbd; ++i) {
            normSq += static_cast<double>(rawEmb[i]) * static_cast<double>(rawEmb[i]);
        }
        float invNorm = (normSq > 1e-12) ? static_cast<float>(1.0 / std::sqrt(normSq)) : 1.0f;
        for (int32_t i = 0; i < nEmbd; ++i) {
            normEmb[static_cast<size_t>(i)] = rawEmb[i] * invNorm;
        }

        jfloatArray outArr = env->NewFloatArray(nEmbd);
        if (outArr) {
            env->SetFloatArrayRegion(outArr, 0, nEmbd, normEmb.data());
        }
        return outArr;
    } catch (const std::exception& e) {
        LOGE("nativeComputeEmbedding caught C++ exception: %s", e.what());
        return nullptr;
    } catch (...) {
        LOGE("nativeComputeEmbedding caught unknown C++ exception");
        return nullptr;
    }
}

}
