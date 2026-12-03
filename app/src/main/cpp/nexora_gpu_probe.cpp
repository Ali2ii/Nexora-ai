#include <jni.h>
#include <dlfcn.h>
#include <android/log.h>
#include <vulkan/vulkan.h>
#include <chrono>
#include <cstdint>
#include <cstring>
#include <sstream>
#include <string>
#include <vector>

#define LOG_TAG "NexoraGpuProbe"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN, LOG_TAG, __VA_ARGS__)

namespace {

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

std::string vkDeviceTypeName(VkPhysicalDeviceType type) {
    switch (type) {
        case VK_PHYSICAL_DEVICE_TYPE_INTEGRATED_GPU: return "INTEGRATED_GPU";
        case VK_PHYSICAL_DEVICE_TYPE_DISCRETE_GPU: return "DISCRETE_GPU";
        case VK_PHYSICAL_DEVICE_TYPE_VIRTUAL_GPU: return "VIRTUAL_GPU";
        case VK_PHYSICAL_DEVICE_TYPE_CPU: return "CPU";
        default: return "OTHER";
    }
}

std::string vkVendorName(uint32_t vendorId) {
    switch (vendorId) {
        case 0x13B5: return "Arm (Mali)";
        case 0x5143: return "Qualcomm (Adreno)";
        case 0x1010: return "Imagination (PowerVR)";
        case 0x10DE: return "NVIDIA";
        case 0x1002: return "AMD";
        case 0x8086: return "Intel";
        case 0x1AE0: return "Google";
        default: {
            std::ostringstream oss;
            oss << "0x" << std::hex << vendorId;
            return oss.str();
        }
    }
}

std::string formatVkVersion(uint32_t v) {
    std::ostringstream oss;
    oss << VK_API_VERSION_MAJOR(v) << "." << VK_API_VERSION_MINOR(v) << "." << VK_API_VERSION_PATCH(v);
    return oss.str();
}

// Minimal OpenCL C ABI declarations loaded dynamically via dlopen/dlsym (no bundled OpenCL library)
typedef int32_t cl_int;
typedef uint32_t cl_uint;
typedef uint64_t cl_ulong;
typedef uint64_t cl_bitfield;
typedef void* cl_platform_id;
typedef void* cl_device_id;

constexpr cl_bitfield CL_DEVICE_TYPE_ALL_VAL = 0xFFFFFFFFULL;
constexpr cl_uint CL_PLATFORM_NAME_VAL = 0x0902;
constexpr cl_uint CL_PLATFORM_VENDOR_VAL = 0x0903;
constexpr cl_uint CL_DEVICE_NAME_VAL = 0x102B;
constexpr cl_uint CL_DEVICE_VERSION_VAL = 0x102F;
constexpr cl_uint CL_DEVICE_MAX_COMPUTE_UNITS_VAL = 0x1002;
constexpr cl_uint CL_DEVICE_MAX_WORK_GROUP_SIZE_VAL = 0x1004;
constexpr cl_uint CL_DEVICE_GLOBAL_MEM_SIZE_VAL = 0x101F;

typedef cl_int (*pfn_clGetPlatformIDs)(cl_uint, cl_platform_id*, cl_uint*);
typedef cl_int (*pfn_clGetPlatformInfo)(cl_platform_id, cl_uint, size_t, void*, size_t*);
typedef cl_int (*pfn_clGetDeviceIDs)(cl_platform_id, cl_bitfield, cl_uint, cl_device_id*, cl_uint*);
typedef cl_int (*pfn_clGetDeviceInfo)(cl_device_id, cl_uint, size_t, void*, size_t*);

std::string probeVulkanJson() {
    std::ostringstream json;
    void* lib = dlopen("libvulkan.so", RTLD_NOW | RTLD_LOCAL);
    if (!lib) {
        const char* err = dlerror();
        json << "{\"available\":false,\"error\":\"" << jsonEscape(err ? err : "libvulkan.so unavailable") << "\",\"devices\":[]}";
        return json.str();
    }

    auto getInstanceProcAddr = reinterpret_cast<PFN_vkGetInstanceProcAddr>(dlsym(lib, "vkGetInstanceProcAddr"));
    if (!getInstanceProcAddr) {
        dlclose(lib);
        json << "{\"available\":false,\"error\":\"vkGetInstanceProcAddr symbol missing\",\"devices\":[]}";
        return json.str();
    }

    auto createInstance = reinterpret_cast<PFN_vkCreateInstance>(getInstanceProcAddr(nullptr, "vkCreateInstance"));
    auto enumInstanceVersion = reinterpret_cast<PFN_vkEnumerateInstanceVersion>(getInstanceProcAddr(nullptr, "vkEnumerateInstanceVersion"));
    if (!createInstance) {
        dlclose(lib);
        json << "{\"available\":false,\"error\":\"vkCreateInstance unavailable\",\"devices\":[]}";
        return json.str();
    }

    uint32_t loaderVersion = VK_API_VERSION_1_0;
    if (enumInstanceVersion) {
        enumInstanceVersion(&loaderVersion);
    }

    VkApplicationInfo appInfo{};
    appInfo.sType = VK_STRUCTURE_TYPE_APPLICATION_INFO;
    appInfo.pApplicationName = "NexoraAI";
    appInfo.applicationVersion = VK_MAKE_VERSION(1, 0, 0);
    appInfo.pEngineName = "NexoraDiagnostics";
    appInfo.engineVersion = VK_MAKE_VERSION(1, 0, 0);
    appInfo.apiVersion = VK_API_VERSION_1_1;

    VkInstanceCreateInfo createInfo{};
    createInfo.sType = VK_STRUCTURE_TYPE_INSTANCE_CREATE_INFO;
    createInfo.pApplicationInfo = &appInfo;

    VkInstance instance = VK_NULL_HANDLE;
    VkResult res = createInstance(&createInfo, nullptr, &instance);
    if (res != VK_SUCCESS || instance == VK_NULL_HANDLE) {
        dlclose(lib);
        json << "{\"available\":false,\"error\":\"vkCreateInstance failed with VkResult " << res << "\",\"devices\":[]}";
        return json.str();
    }

    auto destroyInstance = reinterpret_cast<PFN_vkDestroyInstance>(getInstanceProcAddr(instance, "vkDestroyInstance"));
    auto enumPhysicalDevices = reinterpret_cast<PFN_vkEnumeratePhysicalDevices>(getInstanceProcAddr(instance, "vkEnumeratePhysicalDevices"));
    auto getProps = reinterpret_cast<PFN_vkGetPhysicalDeviceProperties>(getInstanceProcAddr(instance, "vkGetPhysicalDeviceProperties"));
    auto getQueueProps = reinterpret_cast<PFN_vkGetPhysicalDeviceQueueFamilyProperties>(getInstanceProcAddr(instance, "vkGetPhysicalDeviceQueueFamilyProperties"));
    auto getMemProps = reinterpret_cast<PFN_vkGetPhysicalDeviceMemoryProperties>(getInstanceProcAddr(instance, "vkGetPhysicalDeviceMemoryProperties"));
    auto enumDevExts = reinterpret_cast<PFN_vkEnumerateDeviceExtensionProperties>(getInstanceProcAddr(instance, "vkEnumerateDeviceExtensionProperties"));

    uint32_t deviceCount = 0;
    if (enumPhysicalDevices) {
        enumPhysicalDevices(instance, &deviceCount, nullptr);
    }
    std::vector<VkPhysicalDevice> devices(deviceCount);
    if (deviceCount > 0 && enumPhysicalDevices) {
        enumPhysicalDevices(instance, &deviceCount, devices.data());
    }

    json << "{\"available\":true,\"loaderVersion\":\"" << formatVkVersion(loaderVersion) << "\",\"devices\":[";
    for (uint32_t i = 0; i < deviceCount; ++i) {
        if (i > 0) json << ",";
        VkPhysicalDeviceProperties props{};
        if (getProps) getProps(devices[i], &props);

        uint32_t qCount = 0;
        if (getQueueProps) getQueueProps(devices[i], &qCount, nullptr);
        std::vector<VkQueueFamilyProperties> queues(qCount);
        if (qCount > 0 && getQueueProps) getQueueProps(devices[i], &qCount, queues.data());

        bool hasCompute = false;
        bool hasGraphics = false;
        for (const auto& q : queues) {
            if (q.queueCount > 0 && (q.queueFlags & VK_QUEUE_COMPUTE_BIT)) hasCompute = true;
            if (q.queueCount > 0 && (q.queueFlags & VK_QUEUE_GRAPHICS_BIT)) hasGraphics = true;
        }

        uint64_t deviceLocalBytes = 0;
        if (getMemProps) {
            VkPhysicalDeviceMemoryProperties memProps{};
            getMemProps(devices[i], &memProps);
            for (uint32_t h = 0; h < memProps.memoryHeapCount; ++h) {
                if (memProps.memoryHeaps[h].flags & VK_MEMORY_HEAP_DEVICE_LOCAL_BIT) {
                    deviceLocalBytes += memProps.memoryHeaps[h].size;
                }
            }
        }

        bool hasFp16Int8 = false;
        bool has16BitStorage = false;
        bool has8BitStorage = false;
        bool hasCoopMatrix = false;
        uint32_t extCount = 0;
        if (enumDevExts && enumDevExts(devices[i], nullptr, &extCount, nullptr) == VK_SUCCESS && extCount > 0) {
            std::vector<VkExtensionProperties> exts(extCount);
            if (enumDevExts(devices[i], nullptr, &extCount, exts.data()) == VK_SUCCESS) {
                for (const auto& e : exts) {
                    if (std::strcmp(e.extensionName, "VK_KHR_shader_float16_int8") == 0) hasFp16Int8 = true;
                    if (std::strcmp(e.extensionName, "VK_KHR_16bit_storage") == 0) has16BitStorage = true;
                    if (std::strcmp(e.extensionName, "VK_KHR_8bit_storage") == 0) has8BitStorage = true;
                    if (std::strcmp(e.extensionName, "VK_KHR_cooperative_matrix") == 0) hasCoopMatrix = true;
                }
            }
        }

        // Vulkan 1.2+ promotes 16bit_storage, 8bit_storage, and shader_float16_int8 to core
        if (props.apiVersion >= VK_API_VERSION_1_2) {
            hasFp16Int8 = true;
            has16BitStorage = true;
            has8BitStorage = true;
        }

        json << "{"
             << "\"deviceName\":\"" << jsonEscape(props.deviceName) << "\","
             << "\"deviceType\":\"" << vkDeviceTypeName(props.deviceType) << "\","
             << "\"apiVersion\":\"" << formatVkVersion(props.apiVersion) << "\","
             << "\"driverVersion\":" << props.driverVersion << ","
             << "\"vendorId\":" << props.vendorID << ","
             << "\"vendorName\":\"" << jsonEscape(vkVendorName(props.vendorID)) << "\","
             << "\"deviceId\":" << props.deviceID << ","
             << "\"hasComputeQueue\":" << (hasCompute ? "true" : "false") << ","
             << "\"hasGraphicsQueue\":" << (hasGraphics ? "true" : "false") << ","
             << "\"maxComputeWorkGroupInvocations\":" << props.limits.maxComputeWorkGroupInvocations << ","
             << "\"maxComputeSharedMemoryBytes\":" << props.limits.maxComputeSharedMemorySize << ","
             << "\"deviceLocalMemoryBytes\":" << deviceLocalBytes << ","
             << "\"supportsFp16Int8\":" << (hasFp16Int8 ? "true" : "false") << ","
             << "\"supports16BitStorage\":" << (has16BitStorage ? "true" : "false") << ","
             << "\"supports8BitStorage\":" << (has8BitStorage ? "true" : "false") << ","
             << "\"supportsCooperativeMatrix\":" << (hasCoopMatrix ? "true" : "false") << ","
             << "\"extensionsCount\":" << extCount
             << "}";
    }
    json << "]}";

    if (destroyInstance) destroyInstance(instance, nullptr);
    dlclose(lib);
    return json.str();
}

std::string runVulkanComputeQueueValidationJson() {
    std::ostringstream json;
    void* lib = dlopen("libvulkan.so", RTLD_NOW | RTLD_LOCAL);
    if (!lib) {
        json << "{\"ok\":false,\"error\":\"libvulkan.so not loadable\"}";
        return json.str();
    }

    auto getInstanceProcAddr = reinterpret_cast<PFN_vkGetInstanceProcAddr>(dlsym(lib, "vkGetInstanceProcAddr"));
    if (!getInstanceProcAddr) {
        dlclose(lib);
        json << "{\"ok\":false,\"error\":\"vkGetInstanceProcAddr missing\"}";
        return json.str();
    }

    auto createInstance = reinterpret_cast<PFN_vkCreateInstance>(getInstanceProcAddr(nullptr, "vkCreateInstance"));
    if (!createInstance) {
        dlclose(lib);
        json << "{\"ok\":false,\"error\":\"vkCreateInstance missing\"}";
        return json.str();
    }

    VkApplicationInfo appInfo{};
    appInfo.sType = VK_STRUCTURE_TYPE_APPLICATION_INFO;
    appInfo.pApplicationName = "NexoraVulkanComputeTest";
    appInfo.apiVersion = VK_API_VERSION_1_1;

    VkInstanceCreateInfo ci{};
    ci.sType = VK_STRUCTURE_TYPE_INSTANCE_CREATE_INFO;
    ci.pApplicationInfo = &appInfo;

    VkInstance instance = VK_NULL_HANDLE;
    if (createInstance(&ci, nullptr, &instance) != VK_SUCCESS) {
        dlclose(lib);
        json << "{\"ok\":false,\"error\":\"vkCreateInstance failed\"}";
        return json.str();
    }

    auto destroyInstance = reinterpret_cast<PFN_vkDestroyInstance>(getInstanceProcAddr(instance, "vkDestroyInstance"));
    auto enumPhys = reinterpret_cast<PFN_vkEnumeratePhysicalDevices>(getInstanceProcAddr(instance, "vkEnumeratePhysicalDevices"));
    auto getProps = reinterpret_cast<PFN_vkGetPhysicalDeviceProperties>(getInstanceProcAddr(instance, "vkGetPhysicalDeviceProperties"));
    auto getQueueProps = reinterpret_cast<PFN_vkGetPhysicalDeviceQueueFamilyProperties>(getInstanceProcAddr(instance, "vkGetPhysicalDeviceQueueFamilyProperties"));
    auto getMemProps = reinterpret_cast<PFN_vkGetPhysicalDeviceMemoryProperties>(getInstanceProcAddr(instance, "vkGetPhysicalDeviceMemoryProperties"));
    auto createDevice = reinterpret_cast<PFN_vkCreateDevice>(getInstanceProcAddr(instance, "vkCreateDevice"));
    auto getDeviceProcAddr = reinterpret_cast<PFN_vkGetDeviceProcAddr>(getInstanceProcAddr(instance, "vkGetDeviceProcAddr"));

    uint32_t count = 0;
    enumPhys(instance, &count, nullptr);
    if (count == 0) {
        destroyInstance(instance, nullptr);
        dlclose(lib);
        json << "{\"ok\":false,\"error\":\"No Vulkan physical devices enumerated\"}";
        return json.str();
    }
    std::vector<VkPhysicalDevice> physList(count);
    enumPhys(instance, &count, physList.data());

    VkPhysicalDevice chosen = physList[0];
    VkPhysicalDeviceProperties chosenProps{};
    getProps(chosen, &chosenProps);

    uint32_t qCount = 0;
    getQueueProps(chosen, &qCount, nullptr);
    std::vector<VkQueueFamilyProperties> queues(qCount);
    getQueueProps(chosen, &qCount, queues.data());

    int computeFamily = -1;
    for (uint32_t q = 0; q < qCount; ++q) {
        if (queues[q].queueCount > 0 && (queues[q].queueFlags & VK_QUEUE_COMPUTE_BIT)) {
            computeFamily = static_cast<int>(q);
            break;
        }
    }
    if (computeFamily < 0) {
        destroyInstance(instance, nullptr);
        dlclose(lib);
        json << "{\"ok\":false,\"device\":\"" << jsonEscape(chosenProps.deviceName)
             << "\",\"error\":\"No VK_QUEUE_COMPUTE_BIT queue family exposed\"}";
        return json.str();
    }

    float priority = 1.0f;
    VkDeviceQueueCreateInfo qci{};
    qci.sType = VK_STRUCTURE_TYPE_DEVICE_QUEUE_CREATE_INFO;
    qci.queueFamilyIndex = static_cast<uint32_t>(computeFamily);
    qci.queueCount = 1;
    qci.pQueuePriorities = &priority;

    VkDeviceCreateInfo dci{};
    dci.sType = VK_STRUCTURE_TYPE_DEVICE_CREATE_INFO;
    dci.queueCreateInfoCount = 1;
    dci.pQueueCreateInfos = &qci;

    VkDevice device = VK_NULL_HANDLE;
    VkResult devRes = createDevice(chosen, &dci, nullptr, &device);
    if (devRes != VK_SUCCESS || device == VK_NULL_HANDLE) {
        destroyInstance(instance, nullptr);
        dlclose(lib);
        json << "{\"ok\":false,\"device\":\"" << jsonEscape(chosenProps.deviceName)
             << "\",\"error\":\"vkCreateDevice failed (" << devRes << ")\"}";
        return json.str();
    }

    auto destroyDevice = reinterpret_cast<PFN_vkDestroyDevice>(getDeviceProcAddr(device, "vkDestroyDevice"));
    auto getDeviceQueue = reinterpret_cast<PFN_vkGetDeviceQueue>(getDeviceProcAddr(device, "vkGetDeviceQueue"));
    auto createBuffer = reinterpret_cast<PFN_vkCreateBuffer>(getDeviceProcAddr(device, "vkCreateBuffer"));
    auto destroyBuffer = reinterpret_cast<PFN_vkDestroyBuffer>(getDeviceProcAddr(device, "vkDestroyBuffer"));
    auto getBufMemReq = reinterpret_cast<PFN_vkGetBufferMemoryRequirements>(getDeviceProcAddr(device, "vkGetBufferMemoryRequirements"));
    auto allocMem = reinterpret_cast<PFN_vkAllocateMemory>(getDeviceProcAddr(device, "vkAllocateMemory"));
    auto freeMem = reinterpret_cast<PFN_vkFreeMemory>(getDeviceProcAddr(device, "vkFreeMemory"));
    auto bindBufMem = reinterpret_cast<PFN_vkBindBufferMemory>(getDeviceProcAddr(device, "vkBindBufferMemory"));
    auto mapMem = reinterpret_cast<PFN_vkMapMemory>(getDeviceProcAddr(device, "vkMapMemory"));
    auto unmapMem = reinterpret_cast<PFN_vkUnmapMemory>(getDeviceProcAddr(device, "vkUnmapMemory"));
    auto createCmdPool = reinterpret_cast<PFN_vkCreateCommandPool>(getDeviceProcAddr(device, "vkCreateCommandPool"));
    auto destroyCmdPool = reinterpret_cast<PFN_vkDestroyCommandPool>(getDeviceProcAddr(device, "vkDestroyCommandPool"));
    auto allocCmdBufs = reinterpret_cast<PFN_vkAllocateCommandBuffers>(getDeviceProcAddr(device, "vkAllocateCommandBuffers"));
    auto beginCmdBuf = reinterpret_cast<PFN_vkBeginCommandBuffer>(getDeviceProcAddr(device, "vkBeginCommandBuffer"));
    auto endCmdBuf = reinterpret_cast<PFN_vkEndCommandBuffer>(getDeviceProcAddr(device, "vkEndCommandBuffer"));
    auto cmdFillBuffer = reinterpret_cast<PFN_vkCmdFillBuffer>(getDeviceProcAddr(device, "vkCmdFillBuffer"));
    auto queueSubmit = reinterpret_cast<PFN_vkQueueSubmit>(getDeviceProcAddr(device, "vkQueueSubmit"));
    auto queueWaitIdle = reinterpret_cast<PFN_vkQueueWaitIdle>(getDeviceProcAddr(device, "vkQueueWaitIdle"));

    constexpr uint32_t kElementCount = 65536; // 256 KB buffer
    constexpr VkDeviceSize kBufSize = kElementCount * sizeof(uint32_t);
    constexpr uint32_t kPattern = 0x4E585241u; // "NXRA"

    VkBuffer buffer = VK_NULL_HANDLE;
    VkDeviceMemory mem = VK_NULL_HANDLE;
    VkCommandPool pool = VK_NULL_HANDLE;

    auto startTime = std::chrono::steady_clock::now();
    bool ok = false;
    std::string errMsg;

    VkBufferCreateInfo bci{};
    bci.sType = VK_STRUCTURE_TYPE_BUFFER_CREATE_INFO;
    bci.size = kBufSize;
    bci.usage = VK_BUFFER_USAGE_STORAGE_BUFFER_BIT | VK_BUFFER_USAGE_TRANSFER_DST_BIT;
    bci.sharingMode = VK_SHARING_MODE_EXCLUSIVE;

    if (createBuffer(device, &bci, nullptr, &buffer) == VK_SUCCESS) {
        VkMemoryRequirements req{};
        getBufMemReq(device, buffer, &req);
        VkPhysicalDeviceMemoryProperties mp{};
        getMemProps(chosen, &mp);

        int memTypeIdx = -1;
        uint32_t desired = VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT | VK_MEMORY_PROPERTY_HOST_COHERENT_BIT;
        for (uint32_t t = 0; t < mp.memoryTypeCount; ++t) {
            if ((req.memoryTypeBits & (1u << t)) && ((mp.memoryTypes[t].propertyFlags & desired) == desired)) {
                memTypeIdx = static_cast<int>(t);
                break;
            }
        }
        if (memTypeIdx >= 0) {
            VkMemoryAllocateInfo mai{};
            mai.sType = VK_STRUCTURE_TYPE_MEMORY_ALLOCATE_INFO;
            mai.allocationSize = req.size;
            mai.memoryTypeIndex = static_cast<uint32_t>(memTypeIdx);
            if (allocMem(device, &mai, nullptr, &mem) == VK_SUCCESS &&
                bindBufMem(device, buffer, mem, 0) == VK_SUCCESS) {
                VkCommandPoolCreateInfo cpci{};
                cpci.sType = VK_STRUCTURE_TYPE_COMMAND_POOL_CREATE_INFO;
                cpci.queueFamilyIndex = static_cast<uint32_t>(computeFamily);
                if (createCmdPool(device, &cpci, nullptr, &pool) == VK_SUCCESS) {
                    VkCommandBufferAllocateInfo cbai{};
                    cbai.sType = VK_STRUCTURE_TYPE_COMMAND_BUFFER_ALLOCATE_INFO;
                    cbai.commandPool = pool;
                    cbai.level = VK_COMMAND_BUFFER_LEVEL_PRIMARY;
                    cbai.commandBufferCount = 1;
                    VkCommandBuffer cmdBuf = VK_NULL_HANDLE;
                    if (allocCmdBufs(device, &cbai, &cmdBuf) == VK_SUCCESS) {
                        VkCommandBufferBeginInfo bi{};
                        bi.sType = VK_STRUCTURE_TYPE_COMMAND_BUFFER_BEGIN_INFO;
                        bi.flags = VK_COMMAND_BUFFER_USAGE_ONE_TIME_SUBMIT_BIT;
                        beginCmdBuf(cmdBuf, &bi);
                        cmdFillBuffer(cmdBuf, buffer, 0, kBufSize, kPattern);
                        endCmdBuf(cmdBuf);

                        VkQueue queue = VK_NULL_HANDLE;
                        getDeviceQueue(device, static_cast<uint32_t>(computeFamily), 0, &queue);
                        VkSubmitInfo si{};
                        si.sType = VK_STRUCTURE_TYPE_SUBMIT_INFO;
                        si.commandBufferCount = 1;
                        si.pCommandBuffers = &cmdBuf;

                        if (queueSubmit(queue, 1, &si, VK_NULL_HANDLE) == VK_SUCCESS &&
                            queueWaitIdle(queue) == VK_SUCCESS) {
                            void* mapped = nullptr;
                            if (mapMem(device, mem, 0, kBufSize, 0, &mapped) == VK_SUCCESS && mapped != nullptr) {
                                auto* words = static_cast<uint32_t*>(mapped);
                                ok = (words[0] == kPattern && words[kElementCount / 2] == kPattern && words[kElementCount - 1] == kPattern);
                                if (!ok) errMsg = "Vulkan compute-queue readback mismatch";
                                unmapMem(device, mem);
                            } else {
                                errMsg = "vkMapMemory failed";
                            }
                        } else {
                            errMsg = "Vulkan compute queue submission failed";
                        }
                    } else {
                        errMsg = "vkAllocateCommandBuffers failed";
                    }
                } else {
                    errMsg = "vkCreateCommandPool failed";
                }
            } else {
                errMsg = "vkAllocateMemory/vkBindBufferMemory failed";
            }
        } else {
            errMsg = "No HOST_VISIBLE|HOST_COHERENT Vulkan memory heap found";
        }
    } else {
        errMsg = "vkCreateBuffer failed";
    }

    auto endTime = std::chrono::steady_clock::now();
    long long elapsedMs = std::chrono::duration_cast<std::chrono::milliseconds>(endTime - startTime).count();
    if (elapsedMs < 1) elapsedMs = 1;

    if (pool != VK_NULL_HANDLE) destroyCmdPool(device, pool, nullptr);
    if (buffer != VK_NULL_HANDLE) destroyBuffer(device, buffer, nullptr);
    if (mem != VK_NULL_HANDLE) freeMem(device, mem, nullptr);
    destroyDevice(device, nullptr);
    destroyInstance(instance, nullptr);
    dlclose(lib);

    json << "{\"ok\":" << (ok ? "true" : "false")
         << ",\"device\":\"" << jsonEscape(chosenProps.deviceName) << "\""
         << ",\"apiVersion\":\"" << formatVkVersion(chosenProps.apiVersion) << "\""
         << ",\"queueFamily\":" << computeFamily
         << ",\"elements\":" << kElementCount
         << ",\"durationMs\":" << elapsedMs
         << ",\"error\":\"" << jsonEscape(errMsg) << "\"}";
    return json.str();
}

std::string probeOpenClJson() {
    std::ostringstream json;
    const char* candidates[] = {
        "libOpenCL.so",
        "/vendor/lib64/libOpenCL.so",
        "/system/vendor/lib64/libOpenCL.so",
        "/vendor/lib64/egl/libGLES_mali.so"
    };

    void* lib = nullptr;
    std::string loadedPath;
    std::string lastError;

    for (const char* path : candidates) {
        dlerror();
        void* handle = dlopen(path, RTLD_NOW | RTLD_LOCAL);
        if (handle) {
            auto getPlatforms = reinterpret_cast<pfn_clGetPlatformIDs>(dlsym(handle, "clGetPlatformIDs"));
            if (getPlatforms) {
                lib = handle;
                loadedPath = path;
                break;
            } else {
                lastError = std::string(path) + " loaded but does not export clGetPlatformIDs";
                dlclose(handle);
            }
        } else {
            const char* err = dlerror();
            if (err && lastError.empty()) {
                lastError = err;
            }
        }
    }

    if (!lib) {
        json << "{\"accessible\":false,\"detail\":\""
             << jsonEscape(lastError.empty() ? "OpenCL runtime not accessible to app linker namespace" : lastError)
             << "\",\"devices\":[]}";
        return json.str();
    }

    auto getPlatforms = reinterpret_cast<pfn_clGetPlatformIDs>(dlsym(lib, "clGetPlatformIDs"));
    auto getPlatformInfo = reinterpret_cast<pfn_clGetPlatformInfo>(dlsym(lib, "clGetPlatformInfo"));
    auto getDevices = reinterpret_cast<pfn_clGetDeviceIDs>(dlsym(lib, "clGetDeviceIDs"));
    auto getDeviceInfo = reinterpret_cast<pfn_clGetDeviceInfo>(dlsym(lib, "clGetDeviceInfo"));

    cl_uint numPlatforms = 0;
    if (!getPlatforms || getPlatforms(0, nullptr, &numPlatforms) != 0 || numPlatforms == 0) {
        dlclose(lib);
        json << "{\"accessible\":true,\"library\":\"" << jsonEscape(loadedPath)
             << "\",\"detail\":\"OpenCL library loaded but reported 0 platforms\",\"devices\":[]}";
        return json.str();
    }

    std::vector<cl_platform_id> platforms(numPlatforms);
    getPlatforms(numPlatforms, platforms.data(), nullptr);

    json << "{\"accessible\":true,\"library\":\"" << jsonEscape(loadedPath) << "\",\"detail\":\"Enumerated "
         << numPlatforms << " OpenCL platform(s)\",\"devices\":[";

    bool firstDev = true;
    for (cl_platform_id plat : platforms) {
        char platName[256] = {0};
        char platVendor[256] = {0};
        if (getPlatformInfo) {
            getPlatformInfo(plat, CL_PLATFORM_NAME_VAL, sizeof(platName) - 1, platName, nullptr);
            getPlatformInfo(plat, CL_PLATFORM_VENDOR_VAL, sizeof(platVendor) - 1, platVendor, nullptr);
        }
        cl_uint numDevs = 0;
        if (!getDevices || getDevices(plat, CL_DEVICE_TYPE_ALL_VAL, 0, nullptr, &numDevs) != 0 || numDevs == 0) {
            continue;
        }
        std::vector<cl_device_id> devs(numDevs);
        getDevices(plat, CL_DEVICE_TYPE_ALL_VAL, numDevs, devs.data(), nullptr);

        for (cl_device_id dev : devs) {
            char devName[256] = {0};
            char devVer[256] = {0};
            cl_uint computeUnits = 0;
            size_t maxWg = 0;
            cl_ulong globalMem = 0;
            if (getDeviceInfo) {
                getDeviceInfo(dev, CL_DEVICE_NAME_VAL, sizeof(devName) - 1, devName, nullptr);
                getDeviceInfo(dev, CL_DEVICE_VERSION_VAL, sizeof(devVer) - 1, devVer, nullptr);
                getDeviceInfo(dev, CL_DEVICE_MAX_COMPUTE_UNITS_VAL, sizeof(computeUnits), &computeUnits, nullptr);
                getDeviceInfo(dev, CL_DEVICE_MAX_WORK_GROUP_SIZE_VAL, sizeof(maxWg), &maxWg, nullptr);
                getDeviceInfo(dev, CL_DEVICE_GLOBAL_MEM_SIZE_VAL, sizeof(globalMem), &globalMem, nullptr);
            }
            if (!firstDev) json << ",";
            firstDev = false;
            json << "{"
                 << "\"platformName\":\"" << jsonEscape(platName) << "\","
                 << "\"platformVendor\":\"" << jsonEscape(platVendor) << "\","
                 << "\"deviceName\":\"" << jsonEscape(devName) << "\","
                 << "\"deviceVersion\":\"" << jsonEscape(devVer) << "\","
                 << "\"computeUnits\":" << computeUnits << ","
                 << "\"maxWorkGroupSize\":" << static_cast<uint64_t>(maxWg) << ","
                 << "\"globalMemBytes\":" << globalMem
                 << "}";
        }
    }
    json << "]}";
    dlclose(lib);
    return json.str();
}

// Dynamic NNAPI C ABI declarations (API 29+, loaded via dlopen("libneuralnetworks.so"))
struct ANeuralNetworksDevice;
typedef int (*pfn_ANeuralNetworks_getDeviceCount)(uint32_t* numDevices);
typedef int (*pfn_ANeuralNetworks_getDevice)(uint32_t devIndex, ANeuralNetworksDevice** device);
typedef int (*pfn_ANeuralNetworksDevice_getName)(const ANeuralNetworksDevice* device, const char** name);
typedef int (*pfn_ANeuralNetworksDevice_getVersion)(const ANeuralNetworksDevice* device, const char** version);
typedef int (*pfn_ANeuralNetworksDevice_getType)(const ANeuralNetworksDevice* device, int32_t* type);
typedef int (*pfn_ANeuralNetworksDevice_getFeatureLevel)(const ANeuralNetworksDevice* device, int64_t* featureLevel);

std::string nnapiTypeName(int32_t type) {
    switch (type) {
        case 2: return "CPU";
        case 3: return "GPU";
        case 4: return "ACCELERATOR"; // NPU / APU / DSP
        default: return "OTHER";
    }
}

std::string probeNpuNnapiJson() {
    std::ostringstream json;

    // 1. Probe Android NNAPI (libneuralnetworks.so)
    bool nnapiLoaded = false;
    std::string nnapiError;
    struct NnapiDevEntry {
        std::string name;
        std::string version;
        std::string type;
        int64_t featureLevel;
    };
    std::vector<NnapiDevEntry> nnapiDevices;

    void* nnLib = dlopen("libneuralnetworks.so", RTLD_NOW | RTLD_LOCAL);
    if (!nnLib) {
        const char* err = dlerror();
        nnapiError = err ? err : "libneuralnetworks.so unavailable";
    } else {
        auto getCount = reinterpret_cast<pfn_ANeuralNetworks_getDeviceCount>(dlsym(nnLib, "ANeuralNetworks_getDeviceCount"));
        auto getDevice = reinterpret_cast<pfn_ANeuralNetworks_getDevice>(dlsym(nnLib, "ANeuralNetworks_getDevice"));
        auto getName = reinterpret_cast<pfn_ANeuralNetworksDevice_getName>(dlsym(nnLib, "ANeuralNetworksDevice_getName"));
        auto getVersion = reinterpret_cast<pfn_ANeuralNetworksDevice_getVersion>(dlsym(nnLib, "ANeuralNetworksDevice_getVersion"));
        auto getType = reinterpret_cast<pfn_ANeuralNetworksDevice_getType>(dlsym(nnLib, "ANeuralNetworksDevice_getType"));
        auto getFeatureLevel = reinterpret_cast<pfn_ANeuralNetworksDevice_getFeatureLevel>(dlsym(nnLib, "ANeuralNetworksDevice_getFeatureLevel"));

        if (!getCount || !getDevice || !getName) {
            nnapiError = "NNAPI device enumeration symbols require Android 10 (API 29+)";
        } else {
            nnapiLoaded = true;
            uint32_t devCount = 0;
            if (getCount(&devCount) == 0 && devCount > 0) {
                for (uint32_t i = 0; i < devCount; ++i) {
                    ANeuralNetworksDevice* dev = nullptr;
                    if (getDevice(i, &dev) == 0 && dev != nullptr) {
                        const char* namePtr = nullptr;
                        const char* verPtr = nullptr;
                        int32_t dtype = 1;
                        int64_t featLevel = 0;
                        getName(dev, &namePtr);
                        if (getVersion) getVersion(dev, &verPtr);
                        if (getType) getType(dev, &dtype);
                        if (getFeatureLevel) getFeatureLevel(dev, &featLevel);
                        nnapiDevices.push_back({
                            namePtr ? namePtr : "unknown",
                            verPtr ? verPtr : "unknown",
                            nnapiTypeName(dtype),
                            featLevel
                        });
                    }
                }
            } else {
                nnapiError = "ANeuralNetworks_getDeviceCount returned 0 devices";
            }
        }
        dlclose(nnLib);
    }

    // 2. Probe MediaTek NeuroPilot / Neuron vendor libraries honestly (existence vs dlopen accessibility)
    const char* neuroPilotCandidates[] = {
        "/vendor/lib64/libneuron_adapter.so",
        "/vendor/lib64/libneuron_adapter_mgvi.so",
        "/vendor/lib64/libneuronusdk_adapter.mtk.so",
        "/vendor/lib64/libneuropilot_hal_utils.so",
        "/vendor/lib64/libapuwareutils.mtk.so",
        "libneuron_adapter.so"
    };

    std::vector<std::string> foundOnDisk;
    std::vector<std::string> accessibleLibs;
    std::string neuroPilotDetail;

    for (const char* path : neuroPilotCandidates) {
        if (path[0] == '/') {
            FILE* f = std::fopen(path, "rb");
            if (f) {
                std::fclose(f);
                foundOnDisk.emplace_back(path);
            }
        }
        dlerror();
        void* handle = dlopen(path, RTLD_LAZY | RTLD_LOCAL);
        if (handle) {
            accessibleLibs.emplace_back(path);
            dlclose(handle);
        } else {
            const char* err = dlerror();
            if (err && neuroPilotDetail.empty() && path[0] == '/') {
                neuroPilotDetail = err;
            }
        }
    }

    json << "{"
         << "\"nnapiLoaded\":" << (nnapiLoaded ? "true" : "false") << ","
         << "\"nnapiError\":\"" << jsonEscape(nnapiError) << "\","
         << "\"devices\":[";
    for (size_t i = 0; i < nnapiDevices.size(); ++i) {
        if (i > 0) json << ",";
        json << "{"
             << "\"name\":\"" << jsonEscape(nnapiDevices[i].name) << "\","
             << "\"version\":\"" << jsonEscape(nnapiDevices[i].version) << "\","
             << "\"type\":\"" << jsonEscape(nnapiDevices[i].type) << "\","
             << "\"featureLevel\":" << nnapiDevices[i].featureLevel
             << "}";
    }
    json << "],\"neuroPilotFiles\":[";
    for (size_t i = 0; i < foundOnDisk.size(); ++i) {
        if (i > 0) json << ",";
        json << "\"" << jsonEscape(foundOnDisk[i]) << "\"";
    }
    json << "],\"neuroPilotAccessible\":[";
    for (size_t i = 0; i < accessibleLibs.size(); ++i) {
        if (i > 0) json << ",";
        json << "\"" << jsonEscape(accessibleLibs[i]) << "\"";
    }
    json << "],\"neuroPilotDetail\":\"" << jsonEscape(neuroPilotDetail) << "\"}";
    return json.str();
}

} // namespace

extern "C" {

JNIEXPORT jstring JNICALL
Java_com_example_nexora_hardware_NativeGpuProbe_nativeProbeVulkan(JNIEnv* env, jobject) {
    std::string res = probeVulkanJson();
    return env->NewStringUTF(res.c_str());
}

JNIEXPORT jstring JNICALL
Java_com_example_nexora_hardware_NativeGpuProbe_nativeProbeOpenCl(JNIEnv* env, jobject) {
    std::string res = probeOpenClJson();
    return env->NewStringUTF(res.c_str());
}

JNIEXPORT jstring JNICALL
Java_com_example_nexora_hardware_NativeGpuProbe_nativeRunVulkanComputeQueueTest(JNIEnv* env, jobject) {
    std::string res = runVulkanComputeQueueValidationJson();
    return env->NewStringUTF(res.c_str());
}

JNIEXPORT jstring JNICALL
Java_com_example_nexora_hardware_NativeGpuProbe_nativeProbeNpuNnapi(JNIEnv* env, jobject) {
    std::string res = probeNpuNnapiJson();
    return env->NewStringUTF(res.c_str());
}

}
