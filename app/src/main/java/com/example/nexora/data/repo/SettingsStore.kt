package com.example.nexora.data.repo

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.nexoraPrefs: DataStore<Preferences> by preferencesDataStore(name = "nexora_settings")

data class WorkstationPreferences(
    val darkTheme: Boolean = true,
    val telemetryIntervalMs: Int = 2000,
    val defaultTemperature: Float = 0.7f,
    val defaultTopP: Float = 0.9f,
    val defaultContextSize: Int = 2048,
    val defaultMaxTokens: Int = 512,
    val defaultCpuThreads: Int = 4,
    val defaultSystemPrompt: String = "You are Nexora AI, a concise, accurate local assistant running directly on this Android device.",
    val strictOfflineMode: Boolean = false,
    val preferredBackendMode: String = "AUTO", // "AUTO", "LLAMACPP_VULKAN", "LLAMACPP_CPU"
    val gpuOffloadLayers: Int = -1 // -1 = All layers, 0 = CPU only, 1..64 = explicit layer count
)

class SettingsStore(private val context: Context) {

    companion object {
        /** Targets the 4 big performance cores (e.g. Cortex-A715 on Dimensity 8300 Ultra) without spilling onto efficiency cores. */
        const val DEFAULT_PERFORMANCE_CPU_THREADS = 4
    }

    private object Keys {
        val DARK_THEME = booleanPreferencesKey("dark_theme")
        val TELEMETRY_INTERVAL_MS = intPreferencesKey("telemetry_interval_ms")
        val DEFAULT_TEMP = floatPreferencesKey("default_temp")
        val DEFAULT_TOP_P = floatPreferencesKey("default_top_p")
        val DEFAULT_CONTEXT_SIZE = intPreferencesKey("default_context_size")
        val DEFAULT_MAX_TOKENS = intPreferencesKey("default_max_tokens")
        val DEFAULT_CPU_THREADS = intPreferencesKey("default_cpu_threads")
        val DEFAULT_SYSTEM_PROMPT = stringPreferencesKey("default_system_prompt")
        val STRICT_OFFLINE_MODE = booleanPreferencesKey("strict_offline_mode")
        val PREFERRED_BACKEND_MODE = stringPreferencesKey("preferred_backend_mode")
        val GPU_OFFLOAD_LAYERS = intPreferencesKey("gpu_offload_layers")
    }

    val preferences: Flow<WorkstationPreferences> = context.nexoraPrefs.data.map { prefs ->
        WorkstationPreferences(
            darkTheme = prefs[Keys.DARK_THEME] ?: true,
            telemetryIntervalMs = prefs[Keys.TELEMETRY_INTERVAL_MS] ?: 2000,
            defaultTemperature = prefs[Keys.DEFAULT_TEMP] ?: 0.7f,
            defaultTopP = prefs[Keys.DEFAULT_TOP_P] ?: 0.9f,
            defaultContextSize = prefs[Keys.DEFAULT_CONTEXT_SIZE] ?: 2048,
            defaultMaxTokens = prefs[Keys.DEFAULT_MAX_TOKENS] ?: 512,
            defaultCpuThreads = prefs[Keys.DEFAULT_CPU_THREADS]
                ?: DEFAULT_PERFORMANCE_CPU_THREADS.coerceAtMost(Runtime.getRuntime().availableProcessors().coerceAtLeast(1)),
            defaultSystemPrompt = prefs[Keys.DEFAULT_SYSTEM_PROMPT]
                ?: "You are Nexora AI, a concise, accurate local assistant running directly on this Android device.",
            strictOfflineMode = prefs[Keys.STRICT_OFFLINE_MODE] ?: false,
            preferredBackendMode = prefs[Keys.PREFERRED_BACKEND_MODE] ?: "AUTO",
            gpuOffloadLayers = prefs[Keys.GPU_OFFLOAD_LAYERS] ?: -1
        )
    }

    suspend fun updateDarkTheme(enabled: Boolean) {
        context.nexoraPrefs.edit { it[Keys.DARK_THEME] = enabled }
    }

    suspend fun updateTelemetryInterval(intervalMs: Int) {
        context.nexoraPrefs.edit { it[Keys.TELEMETRY_INTERVAL_MS] = intervalMs.coerceIn(1000, 10000) }
    }

    suspend fun updateInferenceDefaults(
        temperature: Float,
        topP: Float,
        contextSize: Int,
        maxTokens: Int,
        cpuThreads: Int,
        systemPrompt: String
    ) {
        context.nexoraPrefs.edit {
            it[Keys.DEFAULT_TEMP] = temperature.coerceIn(0f, 2f)
            it[Keys.DEFAULT_TOP_P] = topP.coerceIn(0.05f, 1f)
            it[Keys.DEFAULT_CONTEXT_SIZE] = contextSize.coerceIn(256, 32768)
            it[Keys.DEFAULT_MAX_TOKENS] = maxTokens.coerceIn(16, 4096)
            it[Keys.DEFAULT_CPU_THREADS] = cpuThreads.coerceIn(1, 16)
            it[Keys.DEFAULT_SYSTEM_PROMPT] = systemPrompt.trim()
        }
    }

    suspend fun updateStrictOfflineMode(enabled: Boolean) {
        context.nexoraPrefs.edit { it[Keys.STRICT_OFFLINE_MODE] = enabled }
    }

    suspend fun updateExecutionBackend(mode: String) {
        context.nexoraPrefs.edit { it[Keys.PREFERRED_BACKEND_MODE] = mode.uppercase() }
    }

    suspend fun updateGpuOffloadLayers(layers: Int) {
        val clamped = if (layers < 0) -1 else layers.coerceIn(0, 64)
        context.nexoraPrefs.edit { it[Keys.GPU_OFFLOAD_LAYERS] = clamped }
    }
}
