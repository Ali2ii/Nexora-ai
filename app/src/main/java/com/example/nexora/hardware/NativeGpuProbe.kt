package com.example.nexora.hardware

data class NativeVulkanProbeResult(
    val available: Boolean,
    val loaderVersion: String?,
    val devices: List<VulkanDeviceInfo>,
    val error: String?
)

data class NativeOpenClProbeResult(
    val accessible: Boolean,
    val library: String?,
    val detail: String,
    val devices: List<OpenClDeviceInfo>
)

data class NativeVulkanComputeTestResult(
    val ok: Boolean,
    val deviceName: String?,
    val apiVersion: String?,
    val queueFamily: Int?,
    val elements: Int,
    val durationMs: Long?,
    val error: String?
)

data class NativeNpuProbeResult(
    val nnapiLoaded: Boolean,
    val nnapiError: String?,
    val devices: List<NnapiDeviceInfo>,
    val neuroPilotFiles: List<String>,
    val neuroPilotAccessible: List<String>,
    val neuroPilotDetail: String?
)

object NativeGpuProbe {
    val isNativeLoaded: Boolean = runCatching {
        System.loadLibrary("nexora_gpu_probe")
        true
    }.getOrDefault(false)

    private external fun nativeProbeVulkan(): String
    private external fun nativeProbeOpenCl(): String
    private external fun nativeRunVulkanComputeQueueTest(): String
    private external fun nativeProbeNpuNnapi(): String

    fun probeVulkan(): NativeVulkanProbeResult {
        if (!isNativeLoaded) {
            return NativeVulkanProbeResult(
                available = false,
                loaderVersion = null,
                devices = emptyList(),
                error = "Native JNI Vulkan probe library unavailable in current runtime"
            )
        }
        return runCatching {
            parseVulkanProbeJson(nativeProbeVulkan())
        }.getOrElse { err ->
            NativeVulkanProbeResult(
                available = false,
                loaderVersion = null,
                devices = emptyList(),
                error = err.message ?: "Vulkan probe threw exception"
            )
        }
    }

    fun probeOpenCl(): NativeOpenClProbeResult {
        if (!isNativeLoaded) {
            return NativeOpenClProbeResult(
                accessible = false,
                library = null,
                detail = "Native JNI OpenCL probe library unavailable in current runtime",
                devices = emptyList()
            )
        }
        return runCatching {
            parseOpenClProbeJson(nativeProbeOpenCl())
        }.getOrElse { err ->
            NativeOpenClProbeResult(
                accessible = false,
                library = null,
                detail = err.message ?: "OpenCL probe threw exception",
                devices = emptyList()
            )
        }
    }

    fun probeNpuNnapi(): NativeNpuProbeResult {
        if (!isNativeLoaded) {
            return NativeNpuProbeResult(
                nnapiLoaded = false,
                nnapiError = "Native JNI hardware probe library unavailable in current runtime",
                devices = emptyList(),
                neuroPilotFiles = emptyList(),
                neuroPilotAccessible = emptyList(),
                neuroPilotDetail = "Native JNI probe not loaded"
            )
        }
        return runCatching {
            parseNpuProbeJson(nativeProbeNpuNnapi())
        }.getOrElse { err ->
            NativeNpuProbeResult(
                nnapiLoaded = false,
                nnapiError = err.message ?: "NNAPI probe threw exception",
                devices = emptyList(),
                neuroPilotFiles = emptyList(),
                neuroPilotAccessible = emptyList(),
                neuroPilotDetail = err.message
            )
        }
    }

    fun runVulkanComputeQueueTest(): NativeVulkanComputeTestResult {
        if (!isNativeLoaded) {
            return NativeVulkanComputeTestResult(
                ok = false,
                deviceName = null,
                apiVersion = null,
                queueFamily = null,
                elements = 0,
                durationMs = null,
                error = "Native JNI Vulkan probe not loaded"
            )
        }
        return runCatching {
            parseVulkanComputeTestJson(nativeRunVulkanComputeQueueTest())
        }.getOrElse { err ->
            NativeVulkanComputeTestResult(
                ok = false,
                deviceName = null,
                apiVersion = null,
                queueFamily = null,
                elements = 0,
                durationMs = null,
                error = err.message ?: "Vulkan compute test failed"
            )
        }
    }

    internal fun parseVulkanComputeTestJson(raw: String): NativeVulkanComputeTestResult {
        val obj = MinimalJson.parseObject(raw)
        return NativeVulkanComputeTestResult(
            ok = obj.bool("ok"),
            deviceName = obj.str("device")?.takeIf { it.isNotBlank() },
            apiVersion = obj.str("apiVersion")?.takeIf { it.isNotBlank() },
            queueFamily = obj.intOrNull("queueFamily"),
            elements = obj.intOrNull("elements") ?: 0,
            durationMs = obj.longOrNull("durationMs"),
            error = obj.str("error")?.takeIf { it.isNotBlank() }
        )
    }

    internal fun parseVulkanProbeJson(raw: String): NativeVulkanProbeResult {
        val obj = MinimalJson.parseObject(raw)
        val avail = obj.bool("available")
        val loader = obj.str("loaderVersion")?.takeIf { it.isNotBlank() }
        val error = obj.str("error")?.takeIf { it.isNotBlank() }
        val devices = obj.objectArray("devices").map { d ->
            VulkanDeviceInfo(
                deviceName = d.str("deviceName") ?: "Unknown GPU",
                deviceType = d.str("deviceType") ?: "OTHER",
                apiVersion = d.str("apiVersion") ?: "Unavailable",
                driverVersion = d.longOrNull("driverVersion") ?: 0L,
                vendorId = d.intOrNull("vendorId") ?: 0,
                vendorName = d.str("vendorName") ?: "Unknown",
                deviceId = (d.longOrNull("deviceId") ?: 0L).toInt(),
                hasComputeQueue = d.bool("hasComputeQueue"),
                hasGraphicsQueue = d.bool("hasGraphicsQueue"),
                maxComputeWorkGroupInvocations = d.intOrNull("maxComputeWorkGroupInvocations") ?: 0,
                maxComputeSharedMemoryBytes = d.intOrNull("maxComputeSharedMemoryBytes") ?: 0,
                deviceLocalMemoryBytes = d.longOrNull("deviceLocalMemoryBytes") ?: 0L,
                supportsFp16Int8 = d.bool("supportsFp16Int8"),
                supports16BitStorage = d.bool("supports16BitStorage"),
                supports8BitStorage = d.bool("supports8BitStorage"),
                supportsCooperativeMatrix = d.bool("supportsCooperativeMatrix"),
                extensionsCount = d.intOrNull("extensionsCount") ?: 0
            )
        }
        return NativeVulkanProbeResult(
            available = avail,
            loaderVersion = loader,
            devices = devices,
            error = error
        )
    }

    internal fun parseOpenClProbeJson(raw: String): NativeOpenClProbeResult {
        val obj = MinimalJson.parseObject(raw)
        val accessible = obj.bool("accessible")
        val library = obj.str("library")?.takeIf { it.isNotBlank() }
        val detail = obj.str("detail") ?: "OpenCL runtime unavailable"
        val devices = obj.objectArray("devices").map { d ->
            OpenClDeviceInfo(
                platformName = d.str("platformName") ?: "Unknown",
                platformVendor = d.str("platformVendor") ?: "Unknown",
                deviceName = d.str("deviceName") ?: "Unknown",
                deviceVersion = d.str("deviceVersion") ?: "Unknown",
                computeUnits = d.intOrNull("computeUnits") ?: 0,
                maxWorkGroupSize = d.longOrNull("maxWorkGroupSize") ?: 0L,
                globalMemBytes = d.longOrNull("globalMemBytes") ?: 0L
            )
        }
        return NativeOpenClProbeResult(
            accessible = accessible,
            library = library,
            detail = detail,
            devices = devices
        )
    }

    internal fun parseNpuProbeJson(raw: String): NativeNpuProbeResult {
        val obj = MinimalJson.parseObject(raw)
        val devices = obj.objectArray("devices").map { d ->
            NnapiDeviceInfo(
                name = d.str("name") ?: "unknown",
                version = d.str("version") ?: "unknown",
                type = d.str("type") ?: "OTHER",
                featureLevel = d.longOrNull("featureLevel") ?: 0L
            )
        }
        return NativeNpuProbeResult(
            nnapiLoaded = obj.bool("nnapiLoaded"),
            nnapiError = obj.str("nnapiError")?.takeIf { it.isNotBlank() },
            devices = devices,
            neuroPilotFiles = obj.strArray("neuroPilotFiles"),
            neuroPilotAccessible = obj.strArray("neuroPilotAccessible"),
            neuroPilotDetail = obj.str("neuroPilotDetail")?.takeIf { it.isNotBlank() }
        )
    }
}

/**
 * Lightweight, zero-dependency recursive-descent JSON reader so JNI probe parsing runs
 * identically on Android runtime and pure-JVM unit tests without org.json stubs.
 */
internal class JsonObj(private val map: Map<String, Any?>) {
    fun str(key: String): String? = map[key] as? String
    fun bool(key: String): Boolean = (map[key] as? Boolean) ?: false
    fun intOrNull(key: String): Int? = (map[key] as? Number)?.toInt()
    fun longOrNull(key: String): Long? = (map[key] as? Number)?.toLong()
    fun strArray(key: String): List<String> =
        (map[key] as? List<*>)?.mapNotNull { it as? String }.orEmpty()
    @Suppress("UNCHECKED_CAST")
    fun objectArray(key: String): List<JsonObj> =
        (map[key] as? List<*>)?.mapNotNull { (it as? Map<String, Any?>)?.let(::JsonObj) }.orEmpty()
}

internal object MinimalJson {
    fun parseObject(src: String): JsonObj {
        val parser = Parser(src)
        @Suppress("UNCHECKED_CAST")
        val m = parser.readValue() as? Map<String, Any?> ?: emptyMap()
        return JsonObj(m)
    }

    private class Parser(private val s: String) {
        private var pos = 0

        fun readValue(): Any? {
            skipWs()
            if (pos >= s.length) return null
            return when (s[pos]) {
                '{' -> readObj()
                '[' -> readArr()
                '"' -> readStr()
                't' -> { pos += 4; true }
                'f' -> { pos += 5; false }
                'n' -> { pos += 4; null }
                else -> readNumber()
            }
        }

        private fun readObj(): Map<String, Any?> {
            val map = LinkedHashMap<String, Any?>()
            pos++ // '{'
            skipWs()
            if (pos < s.length && s[pos] == '}') { pos++; return map }
            while (pos < s.length) {
                skipWs()
                val key = readStr()
                skipWs()
                if (pos < s.length && s[pos] == ':') pos++
                val value = readValue()
                map[key] = value
                skipWs()
                if (pos < s.length && s[pos] == ',') { pos++; continue }
                if (pos < s.length && s[pos] == '}') { pos++; break }
                break
            }
            return map
        }

        private fun readArr(): List<Any?> {
            val list = ArrayList<Any?>()
            pos++ // '['
            skipWs()
            if (pos < s.length && s[pos] == ']') { pos++; return list }
            while (pos < s.length) {
                list.add(readValue())
                skipWs()
                if (pos < s.length && s[pos] == ',') { pos++; continue }
                if (pos < s.length && s[pos] == ']') { pos++; break }
                break
            }
            return list
        }

        private fun readStr(): String {
            pos++ // opening '"'
            val sb = StringBuilder()
            while (pos < s.length) {
                val c = s[pos++]
                if (c == '"') break
                if (c == '\\' && pos < s.length) {
                    when (val esc = s[pos++]) {
                        '"', '\\', '/' -> sb.append(esc)
                        'b' -> sb.append('\b')
                        'f' -> sb.append('\u000C')
                        'n' -> sb.append('\n')
                        'r' -> sb.append('\r')
                        't' -> sb.append('\t')
                        else -> sb.append(esc)
                    }
                } else {
                    sb.append(c)
                }
            }
            return sb.toString()
        }

        private fun readNumber(): Number {
            val start = pos
            while (pos < s.length && (s[pos].isDigit() || s[pos] == '-' || s[pos] == '+' || s[pos] == '.' || s[pos] == 'e' || s[pos] == 'E')) {
                pos++
            }
            val token = s.substring(start, pos)
            return if (token.contains('.') || token.contains('e', true)) {
                token.toDoubleOrNull() ?: 0.0
            } else {
                token.toLongOrNull() ?: 0L
            }
        }

        private fun skipWs() {
            while (pos < s.length && s[pos].isWhitespace()) pos++
        }
    }
}
