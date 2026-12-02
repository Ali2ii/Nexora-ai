package com.example.nexora.ui

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object Formatters {
    const val UNAVAILABLE = "Unavailable"

    fun bytes(bytes: Long?): String {
        if (bytes == null || bytes < 0L) return UNAVAILABLE
        val gb = bytes / (1024.0 * 1024.0 * 1024.0)
        if (gb >= 1.0) return String.format(Locale.US, "%.2f GB", gb)
        val mb = bytes / (1024.0 * 1024.0)
        if (mb >= 1.0) return String.format(Locale.US, "%.1f MB", mb)
        val kb = bytes / 1024.0
        if (kb >= 1.0) return String.format(Locale.US, "%.0f KB", kb)
        return "$bytes B"
    }

    fun percent(value: Float?): String {
        if (value == null || value.isNaN()) return UNAVAILABLE
        return String.format(Locale.US, "%.1f%%", value)
    }

    fun tempC(value: Float?): String {
        if (value == null || value.isNaN()) return UNAVAILABLE
        return String.format(Locale.US, "%.1f°C", value)
    }

    fun tokPerSec(value: Float?): String {
        if (value == null || value.isNaN() || value <= 0f) return UNAVAILABLE
        return String.format(Locale.US, "%.2f tok/s", value)
    }

    fun millis(value: Long?): String {
        if (value == null || value <= 0L) return UNAVAILABLE
        return if (value >= 1000L) {
            String.format(Locale.US, "%.2fs", value / 1000.0)
        } else {
            "${value}ms"
        }
    }

    fun timeShort(epochMs: Long): String {
        val sdf = SimpleDateFormat("HH:mm:ss", Locale.US)
        return sdf.format(Date(epochMs))
    }

    fun dateShort(epochMs: Long): String {
        val sdf = SimpleDateFormat("MMM dd, HH:mm", Locale.US)
        return sdf.format(Date(epochMs))
    }
}
