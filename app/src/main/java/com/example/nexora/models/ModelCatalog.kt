package com.example.nexora.models

data class CatalogModelEntry(
    val id: String,
    val name: String,
    val repoId: String,
    val fileName: String,
    val downloadUrl: String,
    val architecture: String,
    val quantization: String,
    val parameterCount: String,
    val approxSizeBytes: Long,
    val recommendedRamGb: Int,
    val expectedSha256: String?,
    val kotlinCpuCompatible: Boolean,
    val supportsThinking: Boolean,
    val notes: String
)

object ModelCatalog {
    val entries: List<CatalogModelEntry> = listOf(
        CatalogModelEntry(
            id = "smollm2-135m-q8_0",
            name = "SmolLM2 135M Instruct (Q8_0)",
            repoId = "bartowski/SmolLM2-135M-Instruct-GGUF",
            fileName = "SmolLM2-135M-Instruct-Q8_0.gguf",
            downloadUrl = "https://huggingface.co/bartowski/SmolLM2-135M-Instruct-GGUF/resolve/main/SmolLM2-135M-Instruct-Q8_0.gguf",
            architecture = "llama",
            quantization = "Q8_0",
            parameterCount = "135M",
            approxSizeBytes = 145_000_000L,
            recommendedRamGb = 2,
            expectedSha256 = null,
            kotlinCpuCompatible = true,
            supportsThinking = false,
            notes = "Ultra-compact Llama-architecture GGUF in Q8_0. Fast to download and runs directly on the built-in Kotlin CPU engine."
        ),
        CatalogModelEntry(
            id = "smollm2-360m-q8_0",
            name = "SmolLM2 360M Instruct (Q8_0)",
            repoId = "bartowski/SmolLM2-360M-Instruct-GGUF",
            fileName = "SmolLM2-360M-Instruct-Q8_0.gguf",
            downloadUrl = "https://huggingface.co/bartowski/SmolLM2-360M-Instruct-GGUF/resolve/main/SmolLM2-360M-Instruct-Q8_0.gguf",
            architecture = "llama",
            quantization = "Q8_0",
            parameterCount = "360M",
            approxSizeBytes = 386_000_000L,
            recommendedRamGb = 3,
            expectedSha256 = null,
            kotlinCpuCompatible = true,
            supportsThinking = false,
            notes = "Llama-architecture Q8_0 model suitable for on-device CPU testing and low-latency local chat."
        ),
        CatalogModelEntry(
            id = "tinyllama-1.1b-q4_0",
            name = "TinyLlama 1.1B Chat v1.0 (Q4_0)",
            repoId = "TheBloke/TinyLlama-1.1B-Chat-v1.0-GGUF",
            fileName = "tinyllama-1.1b-chat-v1.0.Q4_0.gguf",
            downloadUrl = "https://huggingface.co/TheBloke/TinyLlama-1.1B-Chat-v1.0-GGUF/resolve/main/tinyllama-1.1b-chat-v1.0.Q4_0.gguf",
            architecture = "llama",
            quantization = "Q4_0",
            parameterCount = "1.1B",
            approxSizeBytes = 638_000_000L,
            recommendedRamGb = 4,
            expectedSha256 = null,
            kotlinCpuCompatible = true,
            supportsThinking = false,
            notes = "Classic 1.1B Llama GGUF in Q4_0 format. Directly compatible with built-in Kotlin CPU engine and llama.cpp."
        ),
        CatalogModelEntry(
            id = "qwen2.5-1.5b-q4_k_m",
            name = "Qwen2.5 1.5B Instruct (Q4_K_M)",
            repoId = "Qwen/Qwen2.5-1.5B-Instruct-GGUF",
            fileName = "qwen2.5-1.5b-instruct-q4_k_m.gguf",
            downloadUrl = "https://huggingface.co/Qwen/Qwen2.5-1.5B-Instruct-GGUF/resolve/main/qwen2.5-1.5b-instruct-q4_k_m.gguf",
            architecture = "qwen2",
            quantization = "Q4_K_M",
            parameterCount = "1.5B",
            approxSizeBytes = 1_120_000_000L,
            recommendedRamGb = 6,
            expectedSha256 = null,
            kotlinCpuCompatible = false,
            supportsThinking = false,
            notes = "Requires native llama.cpp NDK backend (qwen2 architecture + Q4_K_M quantization). Recommended target for Dimensity 8300 Ultra once NDK backend is compiled."
        ),
        CatalogModelEntry(
            id = "llama-3.2-3b-q4_k_m",
            name = "Llama 3.2 3B Instruct (Q4_K_M)",
            repoId = "bartowski/Llama-3.2-3B-Instruct-GGUF",
            fileName = "Llama-3.2-3B-Instruct-Q4_K_M.gguf",
            downloadUrl = "https://huggingface.co/bartowski/Llama-3.2-3B-Instruct-GGUF/resolve/main/Llama-3.2-3B-Instruct-Q4_K_M.gguf",
            architecture = "llama",
            quantization = "Q4_K_M",
            parameterCount = "3.2B",
            approxSizeBytes = 2_020_000_000L,
            recommendedRamGb = 8,
            expectedSha256 = null,
            kotlinCpuCompatible = false,
            supportsThinking = false,
            notes = "High-quality 3B model for POCO X6 Pro (8–12 GB RAM). Requires native llama.cpp NDK build for Q4_K_M execution."
        )
    )
}
