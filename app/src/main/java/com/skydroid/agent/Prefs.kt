package com.skydroid.agent

import android.content.Context

object Prefs {
    private const val FILE = "skydroid_prefs"
    private const val KEY_VPS_URL = "vps_url"
    private const val KEY_MODEL = "model"
    private const val KEY_SPEED = "speed"
    private const val KEY_MAX_STEPS = "max_steps"

    const val DEFAULT_VPS_URL = "http://100.64.0.1:11434"
    const val DEFAULT_MODEL = "qwen3-vl:2b-instruct-q4_K_M"
    const val DEFAULT_SPEED = "fast"
    const val DEFAULT_MAX_STEPS = 25

    fun getVpsUrl(ctx: Context): String =
        ctx.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            .getString(KEY_VPS_URL, DEFAULT_VPS_URL)
            ?.trim()
            ?.trimEnd('/')
            .orEmpty()
            .ifEmpty { DEFAULT_VPS_URL }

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

    fun save(ctx: Context, vpsUrl: String, model: String, speed: String, maxSteps: Int) {
        ctx.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit()
            .putString(KEY_VPS_URL, vpsUrl.trim().trimEnd('/'))
            .putString(KEY_MODEL, model.trim())
            .putString(KEY_SPEED, speed)
            .putInt(KEY_MAX_STEPS, maxSteps.coerceIn(3, 60))
            .apply()
    }

    fun settleDelayMs(speed: String): Long = when (speed) {
        "fast" -> 160L
        "balanced" -> 420L
        else -> 900L
    }
}
