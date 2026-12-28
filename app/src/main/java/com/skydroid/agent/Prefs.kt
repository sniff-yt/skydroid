package com.skydroid.agent

import android.content.Context

object Prefs {
    private const val FILE = "skydroid_prefs"
    private const val KEY_VPS_URL = "vps_url"
    private const val KEY_MODEL = "model"
    private const val KEY_SPEED = "speed"
    private const val KEY_MAX_STEPS = "max_steps"
    private const val KEY_THREADS = "num_threads"

    const val DEFAULT_MODEL = "qwen3-vl:2b-instruct-q4_K_M"
    const val DEFAULT_SPEED = "fast"
    const val DEFAULT_MAX_STEPS = 25
    const val DEFAULT_THREADS = 2

    fun normalizeUrl(raw: String): String {
        var s = raw.trim()
        if (s.isEmpty()) return ""
        if (!s.startsWith("http://", ignoreCase = true) && !s.startsWith("https://", ignoreCase = true)) {
            s = "http://$s"
        }
        s = s.trimEnd('/')
        // Strip /api/... if user pasted a full endpoint path
        val apiIdx = s.indexOf("/api/")
        if (apiIdx > 8) s = s.substring(0, apiIdx)
        val afterScheme = s.substringAfter("://")
        val hasPort = afterScheme.substringBefore("/").contains(":")
        if (!hasPort) {
            s = "$s:11434"
        }
        return s.trimEnd('/')
    }

    fun getVpsUrl(ctx: Context): String =
        ctx.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            .getString(KEY_VPS_URL, "")
            ?.trim()
            .orEmpty()

    fun getModel(ctx: Context): String =
        ctx.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            .getString(KEY_MODEL, DEFAULT_MODEL)
            ?.trim()
            .orEmpty()
            .ifEmpty { DEFAULT_MODEL }

    fun getSpeed(ctx: Context): String =
        ctx.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            .getString(KEY_SPEED, DEFAULT_SPEED)
            ?: DEFAULT_SPEED

    fun getMaxSteps(ctx: Context): Int =
        ctx.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            .getInt(KEY_MAX_STEPS, DEFAULT_MAX_STEPS)
            .coerceIn(3, 60)

    fun getThreads(ctx: Context): Int =
        ctx.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            .getInt(KEY_THREADS, DEFAULT_THREADS)
            .coerceIn(1, 32)

    fun save(
        ctx: Context,
        vpsUrl: String,
        model: String = getModel(ctx),
        speed: String = getSpeed(ctx),
        maxSteps: Int = getMaxSteps(ctx),
        threads: Int = getThreads(ctx)
    ) {
        ctx.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit()
            .putString(KEY_VPS_URL, normalizeUrl(vpsUrl))
            .putString(KEY_MODEL, model.trim().ifEmpty { DEFAULT_MODEL })
            .putString(KEY_SPEED, speed)
            .putInt(KEY_MAX_STEPS, maxSteps.coerceIn(3, 60))
            .putInt(KEY_THREADS, threads.coerceIn(1, 32))
            .apply()
    }

    fun settleDelayMs(speed: String): Long = when (speed) {
        "fast" -> 160L
        "balanced" -> 420L
        else -> 900L
    }
}
