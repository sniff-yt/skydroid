package com.skydroid.agent

import android.content.Context

object Prefs {
    private const val FILE = "skydroid_prefs"
    private const val KEY_PROVIDER = "provider_type"
    private const val KEY_KILO_KEY = "kilo_api_key"
    private const val KEY_KILO_MODEL = "kilo_model"
    private const val KEY_KEYLESS_MODEL = "keyless_cloud_model"
    private const val KEY_PHONE_MODEL = "phone_local_model"

    private const val KEY_VPS_URL = "vps_url"
    private const val KEY_MODEL = "model"
    private const val KEY_SPEED = "speed"
    private const val KEY_MAX_STEPS = "max_steps" // 0 = UNLIMITED
    private const val KEY_THREADS = "num_threads"
    private const val KEY_GAME_MODE = "game_mode"
    private const val KEY_SHOW_VH_HUD = "show_virtual_hud"
    private const val KEY_SHOW_CURSOR = "show_ai_cursor"
    private const val KEY_BUDDY_TOUCH = "buddy_interactive_touch"
    private const val KEY_GAME_PROFILE = "game_profile_id"
    private const val KEY_CUSTOM_URL = "custom_api_url"
    private const val KEY_CUSTOM_KEY = "custom_api_key"
    private const val KEY_CUSTOM_MODEL = "custom_api_model"
    private const val KEY_SMART_ROUTER = "smart_router_enabled"
    private const val KEY_REFLEX_MODE = "reflex_mode_enabled"
    private const val KEY_FINE_GRID = "fine_grid_enabled"

    const val DEFAULT_MODEL = "qwen3-vl:2b-instruct-q4_K_M"
    const val DEFAULT_KILO_MODEL = "particle-ai/particle-1:free"
    const val DEFAULT_KEYLESS_MODEL = "particle-ai/particle-1:free"
    const val DEFAULT_PHONE_MODEL = "lfm2.5-vl-450m-int4"
    const val DEFAULT_CUSTOM_URL = "https://generativelanguage.googleapis.com/v1beta/openai/chat/completions"
    const val DEFAULT_CUSTOM_MODEL = "gemini-2.5-flash"
    const val DEFAULT_SPEED = "fast"
    const val DEFAULT_MAX_STEPS = 0 // 0 = Unlimited (∞)
    const val DEFAULT_THREADS = 2
    const val DEFAULT_GAME_PROFILE = GameKnowledge.AUTO_ID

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

    private fun sp(ctx: Context) = ctx.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    fun getProvider(ctx: Context): ProviderType {
        val raw = sp(ctx).getString(KEY_PROVIDER, null)
        // Fresh installs default to Keyless Cloud (works immediately with zero setup!); existing VPS users keep OLLAMA.
        if (raw == null) {
            return if (getVpsUrl(ctx).isNotEmpty()) ProviderType.OLLAMA else ProviderType.KEYLESS
        }
        return ProviderType.fromName(raw)
    }

    fun setProvider(ctx: Context, type: ProviderType) {
        sp(ctx).edit().putString(KEY_PROVIDER, type.name).apply()
    }

    fun getKiloKey(ctx: Context): String = sp(ctx).getString(KEY_KILO_KEY, "")?.trim().orEmpty()
    fun setKiloKey(ctx: Context, key: String) = sp(ctx).edit().putString(KEY_KILO_KEY, key.trim()).apply()

    fun getKiloModel(ctx: Context): String {
        val raw = sp(ctx).getString(KEY_KILO_MODEL, DEFAULT_KILO_MODEL)?.trim().orEmpty()
        return if (ProviderCatalog.KILO_MODELS.any { it.id.equals(raw, ignoreCase = true) }) raw else DEFAULT_KILO_MODEL
    }
    fun setKiloModel(ctx: Context, model: String) = sp(ctx).edit().putString(KEY_KILO_MODEL, model.trim()).apply()

    fun getKeylessModel(ctx: Context): String {
        val raw = sp(ctx).getString(KEY_KEYLESS_MODEL, DEFAULT_KEYLESS_MODEL)?.trim().orEmpty()
        return if (ProviderCatalog.KEYLESS_CLOUD_MODELS.any { it.id.equals(raw, ignoreCase = true) }) raw else DEFAULT_KEYLESS_MODEL
    }
    fun setKeylessModel(ctx: Context, model: String) = sp(ctx).edit().putString(KEY_KEYLESS_MODEL, model.trim()).apply()

    fun getPhoneModel(ctx: Context): String {
        val raw = sp(ctx).getString(KEY_PHONE_MODEL, DEFAULT_PHONE_MODEL)?.trim().orEmpty()
        return if (ProviderCatalog.PHONE_LOCAL_MODELS.any { it.id == raw }) raw else DEFAULT_PHONE_MODEL
    }
    fun setPhoneModel(ctx: Context, id: String) = sp(ctx).edit().putString(KEY_PHONE_MODEL, id.trim()).apply()

    fun getVpsUrl(ctx: Context): String = sp(ctx).getString(KEY_VPS_URL, "")?.trim().orEmpty()

    fun getModel(ctx: Context): String {
        val raw = sp(ctx).getString(KEY_MODEL, DEFAULT_MODEL)?.trim().orEmpty().ifEmpty { DEFAULT_MODEL }
        return if (KeylessModels.supportsVision(raw)) raw else DEFAULT_MODEL
    }

    fun getSpeed(ctx: Context): String = sp(ctx).getString(KEY_SPEED, DEFAULT_SPEED) ?: DEFAULT_SPEED

    fun getMaxSteps(ctx: Context): Int = sp(ctx).getInt(KEY_MAX_STEPS, DEFAULT_MAX_STEPS).coerceAtLeast(0)

    fun getThreads(ctx: Context): Int = sp(ctx).getInt(KEY_THREADS, DEFAULT_THREADS).coerceIn(1, 32)

    fun isGameMode(ctx: Context): Boolean = sp(ctx).getBoolean(KEY_GAME_MODE, false)

    fun showVirtualHud(ctx: Context): Boolean = sp(ctx).getBoolean(KEY_SHOW_VH_HUD, true)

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
        sp(ctx).edit()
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
        sp(ctx).edit().putBoolean(KEY_GAME_MODE, enabled).apply()
    }

    fun showAiCursor(ctx: Context): Boolean = sp(ctx).getBoolean(KEY_SHOW_CURSOR, true)

    fun setShowAiCursor(ctx: Context, show: Boolean) {
        sp(ctx).edit().putBoolean(KEY_SHOW_CURSOR, show).apply()
    }

    /** When ON, the circular M3 Buddy physically glides over and boops each tap target! */
    fun buddyInteractiveTouch(ctx: Context): Boolean = sp(ctx).getBoolean(KEY_BUDDY_TOUCH, false)

    fun setBuddyInteractiveTouch(ctx: Context, enabled: Boolean) {
        sp(ctx).edit().putBoolean(KEY_BUDDY_TOUCH, enabled).apply()
    }

    fun getGameProfile(ctx: Context): String =
        sp(ctx).getString(KEY_GAME_PROFILE, DEFAULT_GAME_PROFILE)?.trim().orEmpty().ifEmpty { DEFAULT_GAME_PROFILE }

    fun setGameProfile(ctx: Context, id: String) {
        sp(ctx).edit().putString(KEY_GAME_PROFILE, id.trim().ifEmpty { DEFAULT_GAME_PROFILE }).apply()
    }

    fun getCustomUrl(ctx: Context): String =
        sp(ctx).getString(KEY_CUSTOM_URL, DEFAULT_CUSTOM_URL)?.trim().orEmpty().ifEmpty { DEFAULT_CUSTOM_URL }

    fun setCustomUrl(ctx: Context, url: String) {
        sp(ctx).edit().putString(KEY_CUSTOM_URL, url.trim().ifEmpty { DEFAULT_CUSTOM_URL }).apply()
    }

    fun getCustomKey(ctx: Context): String =
        sp(ctx).getString(KEY_CUSTOM_KEY, "")?.trim().orEmpty()

    fun setCustomKey(ctx: Context, key: String) {
        sp(ctx).edit().putString(KEY_CUSTOM_KEY, key.trim()).apply()
    }

    fun getCustomModel(ctx: Context): String =
        sp(ctx).getString(KEY_CUSTOM_MODEL, DEFAULT_CUSTOM_MODEL)?.trim().orEmpty().ifEmpty { DEFAULT_CUSTOM_MODEL }

    fun setCustomModel(ctx: Context, model: String) {
        sp(ctx).edit().putString(KEY_CUSTOM_MODEL, model.trim().ifEmpty { DEFAULT_CUSTOM_MODEL }).apply()
    }

    fun isSmartRouterEnabled(ctx: Context): Boolean = sp(ctx).getBoolean(KEY_SMART_ROUTER, true)

    fun setSmartRouterEnabled(ctx: Context, enabled: Boolean) {
        sp(ctx).edit().putBoolean(KEY_SMART_ROUTER, enabled).apply()
    }

    fun isReflexModeEnabled(ctx: Context): Boolean = sp(ctx).getBoolean(KEY_REFLEX_MODE, false)

    fun setReflexModeEnabled(ctx: Context, enabled: Boolean) {
        sp(ctx).edit().putBoolean(KEY_REFLEX_MODE, enabled).apply()
    }

    fun isFineGridEnabled(ctx: Context): Boolean = sp(ctx).getBoolean(KEY_FINE_GRID, false)

    fun setFineGridEnabled(ctx: Context, enabled: Boolean) {
        sp(ctx).edit().putBoolean(KEY_FINE_GRID, enabled).apply()
    }

    /** Crisp responsive settle delays. */
    fun settleDelayMs(speed: String, gameMode: Boolean): Long = when {
        gameMode -> 18L
        speed == "fast" -> 90L
        speed == "balanced" -> 320L
        else -> 750L
    }
}
