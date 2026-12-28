package com.skydroid.agent

import android.content.Context

object Prefs {
    private const val FILE = "skydroid_prefs"
    private const val KEY_VPS_URL = "vps_url"
    private const val KEY_MODEL = "model"
    private const val KEY_SPEED = "speed"
    private const val KEY_MAX_STEPS = "max_steps" // 0 = UNLIMITED
    private const val KEY_THREADS = "num_threads"
    private const val KEY_GAME_MODE = "game_mode"
    private const val KEY_SHOW_VH_HUD = "show_virtual_hud"

    const val DEFAULT_MODEL = "qwen3-vl:2b-instruct-q4_K_M"
    const val DEFAULT_SPEED = "fast"
    const val DEFAULT_MAX_STEPS = 0 // 0 = Unlimited (∞)
    const val DEFAULT_THREADS = 2

    fun normalizeUrl(raw: String): String {
        var s = raw.replace(Regex("\\s+"), "")
        if (s.isEmpty()) return ""
        if (!s.startsWith("http://", ignoreCase = true) && !s.startsWith("https://", ignoreCase = true)) {
            s = "http://$s"
        }
        s = s.trimEnd('/')
        val apiIdx = s.indexOf("/api/")
        if (apiIdx > 8) s = s.substring(0, apiIdx)
        val isHttp = s.startsWith("http://", ignoreCase = true)
        val afterScheme = s.substringAfter("://")
        if (isHttp && !afterScheme.substringBefore("/").contains(":")) {
            s = "$s:11434"
        }
        return s.trimEnd('/')
    }

    fun getVpsUrl(ctx: Context): String =
        ctx.getSharedPreferences(FILE, Context.MODE_PRIVATE).getString(KEY_VPS_URL, "")?.trim().orEmpty()

    fun getModel(ctx: Context): String =
        ctx.getSharedPreferences(FILE, Context.MODE_PRIVATE).getString(KEY_MODEL, DEFAULT_MODEL)
            ?.trim().orEmpty().ifEmpty { DEFAULT_MODEL }

    fun getSpeed(ctx: Context): String =
        ctx.getSharedPreferences(FILE, Context.MODE_PRIVATE).getString(KEY_SPEED, DEFAULT_SPEED) ?: DEFAULT_SPEED

    /** 0 means UNLIMITED (∞). Any positive number limits steps to that value. */
    fun getMaxSteps(ctx: Context): Int =
        ctx.getSharedPreferences(FILE, Context.MODE_PRIVATE).getInt(KEY_MAX_STEPS, DEFAULT_MAX_STEPS).coerceAtLeast(0)

    fun getThreads(ctx: Context): Int =
        ctx.getSharedPreferences(FILE, Context.MODE_PRIVATE).getInt(KEY_THREADS, DEFAULT_THREADS).coerceIn(1, 32)

    fun isGameMode(ctx: Context): Boolean =
        ctx.getSharedPreferences(FILE, Context.MODE_PRIVATE).getBoolean(KEY_GAME_MODE, false)

    fun showVirtualHud(ctx: Context): Boolean =
        ctx.getSharedPreferences(FILE, Context.MODE_PRIVATE).getBoolean(KEY_SHOW_VH_HUD, true)

    fun save(
        ctx: Context,
        vpsUrl: String,
        model: String = getModel(ctx),
        speed: String = getSpeed(ctx),
        maxSteps: Int = getMaxSteps(ctx),
        threads: Int = getThreads(ctx),
        gameMode: Boolean = isGameMode(ctx),
        showHud: Boolean = showVirtualHud(ctx)
    ) {
        ctx.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit()
            .putString(KEY_VPS_URL, normalizeUrl(vpsUrl))
            .putString(KEY_MODEL, model.trim().ifEmpty { DEFAULT_MODEL })
            .putString(KEY_SPEED, speed)
            .putInt(KEY_MAX_STEPS, maxSteps.coerceAtLeast(0))
            .putInt(KEY_THREADS, threads.coerceIn(1, 32))
            .putBoolean(KEY_GAME_MODE, gameMode)
            .putBoolean(KEY_SHOW_VH_HUD, showHud)
            .apply()
    }

    fun setGameMode(ctx: Context, enabled: Boolean) {
        ctx.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit()
            .putBoolean(KEY_GAME_MODE, enabled)
            .apply()
    }

    fun settleDelayMs(speed: String, gameMode: Boolean): Long = when {
        gameMode -> 25L
        speed == "fast" -> 140L
        speed == "balanced" -> 400L
        else -> 850L
    }
}
