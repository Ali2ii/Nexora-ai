package com.example.nexora.hardware

import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLSurface
import android.opengl.GLES20
import android.opengl.GLES30
import android.opengl.GLES31
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs

data class GlesProbeInfo(
    val renderer: String?,
    val vendor: String?,
    val glVersion: String?,
    val glslVersion: String?,
    val computeShaderSupported: Boolean,
    val maxComputeWorkGroupInvocations: Int?,
    val maxComputeSharedMemoryBytes: Int?
)

/**
 * Runs genuine OpenGL ES 3.1 Compute Shader (GL_COMPUTE_SHADER + SSBO) hardware queries
 * and compute workloads on an offscreen EGL pbuffer context.
 *
 * NOTE: A passing OpenGL ES 3.1 compute shader test proves GPU compute shader execution works
 * on the device's graphics driver (e.g., Mali-G615 MC6), NOT that an AI LLM inference backend
 * is executing transformer layers on the GPU.
 */
object GlesComputeValidator {

    private const val EGL_OPENGL_ES3_BIT_KHR = 0x00000040

    private const val COMPUTE_SHADER_SOURCE = """#version 310 es
layout(local_size_x = 64, local_size_y = 1, local_size_z = 1) in;
layout(std430, binding = 0) buffer NexoraComputeBuf {
    float values[];
};
void main() {
    uint idx = gl_GlobalInvocationID.x;
    float x = values[idx];
    // Deterministic FMA-style GPU ALU workload (8 fused multiply-add iterations)
    for (int i = 0; i < 8; i++) {
        x = x * 1.0001 + 0.25;
    }
    values[idx] = x;
}
"""

    fun probeCapabilities(): GlesProbeInfo {
        return withOffscreenContext(preferEs3 = true) { isEs3 ->
            val renderer = GLES20.glGetString(GLES20.GL_RENDERER)?.takeIf { it.isNotBlank() }
            val vendor = GLES20.glGetString(GLES20.GL_VENDOR)?.takeIf { it.isNotBlank() }
            val glVersion = GLES20.glGetString(GLES20.GL_VERSION)?.takeIf { it.isNotBlank() }
            val glslVersion = GLES20.glGetString(GLES20.GL_SHADING_LANGUAGE_VERSION)?.takeIf { it.isNotBlank() }

            val es31Supported = isEs3 && isEs31OrHigher(glVersion)
            var maxInvocations: Int? = null
            var maxSharedMem: Int? = null
            if (es31Supported) {
                val tmp = IntArray(1)
                GLES20.glGetIntegerv(GLES31.GL_MAX_COMPUTE_WORK_GROUP_INVOCATIONS, tmp, 0)
                if (GLES20.glGetError() == GLES20.GL_NO_ERROR && tmp[0] > 0) maxInvocations = tmp[0]
                GLES20.glGetIntegerv(GLES31.GL_MAX_COMPUTE_SHARED_MEMORY_SIZE, tmp, 0)
                if (GLES20.glGetError() == GLES20.GL_NO_ERROR && tmp[0] > 0) maxSharedMem = tmp[0]
            }

            GlesProbeInfo(
                renderer = renderer,
                vendor = vendor,
                glVersion = glVersion,
                glslVersion = glslVersion,
                computeShaderSupported = es31Supported && (maxInvocations ?: 0) > 0,
                maxComputeWorkGroupInvocations = maxInvocations,
                maxComputeSharedMemoryBytes = maxSharedMem
            )
        } ?: GlesProbeInfo(null, null, null, null, false, null, null)
    }

    fun runComputeShaderWorkload(elementCount: Int = 65_536): GpuComputeValidationResult {
        val testedAt = System.currentTimeMillis()
        val alignedCount = ((elementCount + 63) / 64) * 64

        val result = withOffscreenContext(preferEs3 = true) { isEs3 ->
            val renderer = GLES20.glGetString(GLES20.GL_RENDERER) ?: "Unknown GPU"
            val glVersion = GLES20.glGetString(GLES20.GL_VERSION)
            if (!isEs3 || !isEs31OrHigher(glVersion)) {
                return@withOffscreenContext GpuComputeValidationResult(
                    state = GpuDiagnosticState.NOT_SUPPORTED,
                    executionBackend = "OpenGL ES 3.1 Compute Shader",
                    deviceUsed = renderer,
                    workloadDescription = "GL_COMPUTE_SHADER SSBO FMA dispatch",
                    elementsProcessed = 0,
                    durationMs = null,
                    verifiedReadback = false,
                    detail = "Device EGL context does not expose OpenGL ES 3.1+ ($glVersion)",
                    testedAtMs = testedAt
                )
            }

            val shader = GLES20.glCreateShader(GLES31.GL_COMPUTE_SHADER)
            if (shader == 0) {
                return@withOffscreenContext failedResult(renderer, "glCreateShader(GL_COMPUTE_SHADER) returned 0", testedAt)
            }
            val program = GLES20.glCreateProgram()
            val buffers = IntArray(1)

            try {
                GLES20.glShaderSource(shader, COMPUTE_SHADER_SOURCE)
                GLES20.glCompileShader(shader)
                val compileStatus = IntArray(1)
                GLES20.glGetShaderiv(shader, GLES20.GL_COMPILE_STATUS, compileStatus, 0)
                if (compileStatus[0] == 0) {
                    val log = GLES20.glGetShaderInfoLog(shader)
                    return@withOffscreenContext failedResult(renderer, "Compute shader compile failed: $log", testedAt)
                }

                GLES20.glAttachShader(program, shader)
                GLES20.glLinkProgram(program)
                val linkStatus = IntArray(1)
                GLES20.glGetProgramiv(program, GLES20.GL_LINK_STATUS, linkStatus, 0)
                if (linkStatus[0] == 0) {
                    val log = GLES20.glGetProgramInfoLog(program)
                    return@withOffscreenContext failedResult(renderer, "Compute program link failed: $log", testedAt)
                }

                val byteSize = alignedCount * 4
                val inputBuf = ByteBuffer.allocateDirect(byteSize).order(ByteOrder.nativeOrder()).asFloatBuffer()
                for (i in 0 until alignedCount) {
                    inputBuf.put((i % 100) * 0.5f)
                }
                inputBuf.rewind()

                GLES20.glGenBuffers(1, buffers, 0)
                GLES20.glBindBuffer(GLES31.GL_SHADER_STORAGE_BUFFER, buffers[0])
                GLES20.glBufferData(GLES31.GL_SHADER_STORAGE_BUFFER, byteSize, inputBuf, GLES30.GL_DYNAMIC_COPY)
                GLES30.glBindBufferBase(GLES31.GL_SHADER_STORAGE_BUFFER, 0, buffers[0])

                val startNs = System.nanoTime()
                GLES20.glUseProgram(program)
                GLES31.glDispatchCompute(alignedCount / 64, 1, 1)
                GLES31.glMemoryBarrier(GLES31.GL_SHADER_STORAGE_BARRIER_BIT)
                GLES20.glFinish()
                val elapsedMs = ((System.nanoTime() - startNs) / 1_000_000L).coerceAtLeast(1L)

                val mapped = GLES30.glMapBufferRange(
                    GLES31.GL_SHADER_STORAGE_BUFFER,
                    0,
                    byteSize,
                    GLES30.GL_MAP_READ_BIT
                ) as? ByteBuffer

                if (mapped == null) {
                    return@withOffscreenContext failedResult(renderer, "glMapBufferRange returned null after dispatch", testedAt)
                }

                val outFloats = mapped.order(ByteOrder.nativeOrder()).asFloatBuffer()
                val sampleIndices = intArrayOf(0, 17, alignedCount / 2, alignedCount - 1)
                var allMatched = true
                for (idx in sampleIndices) {
                    val expected = expectedFmaResult((idx % 100) * 0.5f)
                    val actual = outFloats.get(idx)
                    if (abs(actual - expected) > 1e-2f) {
                        allMatched = false
                        break
                    }
                }
                GLES30.glUnmapBuffer(GLES31.GL_SHADER_STORAGE_BUFFER)

                if (!allMatched) {
                    return@withOffscreenContext failedResult(renderer, "SSBO readback verification mismatch", testedAt)
                }

                GpuComputeValidationResult(
                    state = GpuDiagnosticState.AVAILABLE,
                    executionBackend = "OpenGL ES 3.1 Compute Shader (SSBO)",
                    deviceUsed = renderer,
                    workloadDescription = "$alignedCount float32 elements × 8 FMA iterations",
                    elementsProcessed = alignedCount,
                    durationMs = elapsedMs,
                    verifiedReadback = true,
                    detail = "Verified real GPU compute shader execution and floating-point readback on $renderer in ${elapsedMs}ms. Note: proves GPU compute works, not AI LLM offloading.",
                    testedAtMs = testedAt
                )
            } finally {
                if (buffers[0] != 0) GLES20.glDeleteBuffers(1, buffers, 0)
                if (program != 0) GLES20.glDeleteProgram(program)
                if (shader != 0) GLES20.glDeleteShader(shader)
            }
        }

        return result ?: failedResult("Unavailable", "Unable to initialize offscreen EGL context", testedAt)
    }

    internal fun expectedFmaResult(initial: Float): Float {
        var x = initial
        repeat(8) { x = x * 1.0001f + 0.25f }
        return x
    }

    private fun isEs31OrHigher(glVersion: String?): Boolean {
        if (glVersion.isNullOrBlank()) return false
        val match = Regex("""OpenGL ES\s+(\d+)\.(\d+)""").find(glVersion) ?: return false
        val major = match.groupValues[1].toIntOrNull() ?: return false
        val minor = match.groupValues[2].toIntOrNull() ?: return false
        return major > 3 || (major == 3 && minor >= 1)
    }

    private fun failedResult(renderer: String, reason: String, testedAt: Long) = GpuComputeValidationResult(
        state = GpuDiagnosticState.FAILED,
        executionBackend = "OpenGL ES 3.1 Compute Shader",
        deviceUsed = renderer,
        workloadDescription = "GL_COMPUTE_SHADER SSBO FMA dispatch",
        elementsProcessed = 0,
        durationMs = null,
        verifiedReadback = false,
        detail = reason,
        testedAtMs = testedAt
    )

    private fun <T> withOffscreenContext(preferEs3: Boolean, block: (isEs3: Boolean) -> T): T? {
        return runCatching {
            val display: EGLDisplay = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
            if (display == EGL14.EGL_NO_DISPLAY) return@runCatching null
            val version = IntArray(2)
            if (!EGL14.eglInitialize(display, version, 0, version, 1)) return@runCatching null

            var surface: EGLSurface = EGL14.EGL_NO_SURFACE
            var context: EGLContext = EGL14.EGL_NO_CONTEXT
            try {
                var isEs3 = false
                var config = if (preferEs3) chooseConfig(display, EGL_OPENGL_ES3_BIT_KHR) else null
                if (config != null) {
                    val ctxAttribs3 = intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 3, EGL14.EGL_NONE)
                    context = EGL14.eglCreateContext(display, config, EGL14.EGL_NO_CONTEXT, ctxAttribs3, 0)
                    if (context != EGL14.EGL_NO_CONTEXT) {
                        isEs3 = true
                    }
                }
                if (context == EGL14.EGL_NO_CONTEXT) {
                    config = chooseConfig(display, EGL14.EGL_OPENGL_ES2_BIT) ?: return@runCatching null
                    val ctxAttribs2 = intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE)
                    context = EGL14.eglCreateContext(display, config, EGL14.EGL_NO_CONTEXT, ctxAttribs2, 0)
                    if (context == EGL14.EGL_NO_CONTEXT) return@runCatching null
                }

                val pbufferAttribs = intArrayOf(EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE)
                surface = EGL14.eglCreatePbufferSurface(display, config, pbufferAttribs, 0)
                if (surface == EGL14.EGL_NO_SURFACE) return@runCatching null
                if (!EGL14.eglMakeCurrent(display, surface, surface, context)) return@runCatching null

                block(isEs3)
            } finally {
                EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
                if (surface != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(display, surface)
                if (context != EGL14.EGL_NO_CONTEXT) EGL14.eglDestroyContext(display, context)
                EGL14.eglTerminate(display)
            }
        }.getOrNull()
    }

    private fun chooseConfig(display: EGLDisplay, renderableType: Int): EGLConfig? {
        val attribs = intArrayOf(
            EGL14.EGL_RENDERABLE_TYPE, renderableType,
            EGL14.EGL_SURFACE_TYPE, EGL14.EGL_PBUFFER_BIT,
            EGL14.EGL_NONE
        )
        val configs = arrayOfNulls<EGLConfig>(1)
        val numConfigs = IntArray(1)
        return if (EGL14.eglChooseConfig(display, attribs, 0, configs, 0, 1, numConfigs, 0) && numConfigs[0] > 0) {
            configs[0]
        } else null
    }
}
