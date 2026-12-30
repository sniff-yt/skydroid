package com.skydroid.agent

import android.content.Context
import android.util.Base64
import okhttp3.ConnectionPool
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.net.URI
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

data class ActionBatch(
    val actions: List<AgentAction>,
    val raw: String,
    val latencyMs: Long,
    val modelUsed: String
)

/** Carries full HTTP error body internally so failover logic can detect account/promotion limits without dumping raw JSON to users. */
class HttpProviderException(
    val code: Int,
    val model: String,
    val endpoint: String,
    val rawBody: String,
    val retryAfterMs: Long = 0L
) : RuntimeException("HTTP $code ($model): ${rawBody.take(120)}")

/**
 * Unified AI client with AUTOMATIC INSTANT FAILOVER across live free models:
 * - If an anonymous endpoint hits explicit PROMOTION_MODEL_LIMIT_REACHED / sign-up / 402 FREE_LIMIT,
 *   the anonymous host is put on cooldown so remaining anonymous models on that host are skipped.
 * - Authenticated API keys and per-model cooldowns stay isolated so a single bad model never locks out others.
 */
class AiClient(
    private val ollama: OllamaClient = OllamaClient(),
    private val nowMs: () -> Long = { System.currentTimeMillis() }
) {
    companion object {
        const val PROMOTION_COOLDOWN_MS = 4L * 60L * 1000L  // 4 min for anonymous account/promo limit
        const val FREE_WINDOW_COOLDOWN_MS = 45L * 1000L     // 45s for short rolling window
        const val MODEL_ERROR_COOLDOWN_MS = 90L * 1000L     // 90s for dead/503/504/timeout model

        const val FRIENDLY_KILO_LIMIT_MSG =
            "Free Kilo limit reached — add a free Kilo key in Models, switch to Local Vision AI, or connect Ollama VPS."
        const val FRIENDLY_CLOUD_LIMIT_MSG =
            "Free cloud rate limit reached — wait a minute, add a free Kilo key in Models, switch to Local Vision AI, or connect Ollama VPS."

        private val hostCooldowns = ConcurrentHashMap<String, Long>()
        private val modelCooldowns = ConcurrentHashMap<String, Long>()

        fun clearCooldowns() {
            hostCooldowns.clear()
            modelCooldowns.clear()
        }

        fun modelCooldownKey(endpoint: String, modelId: String, hasApiKey: Boolean = false): String =
            "${if (hasApiKey) "auth" else "anon"}|${extractHost(endpoint)}|${modelId.lowercase()}"

        fun isModelOnCooldown(
            endpoint: String,
            modelId: String,
            currentTimeMs: Long = System.currentTimeMillis(),
            hasApiKey: Boolean = false
        ): Boolean {
            val key = modelCooldownKey(endpoint, modelId, hasApiKey)
            val until = modelCooldowns[key] ?: return false
            if (currentTimeMs >= until) {
                modelCooldowns.remove(key, until)
                return false
            }
            return true
        }

        fun extractHost(endpoint: String): String =
            runCatching { URI(endpoint).host?.lowercase() }.getOrNull()
                ?.takeIf { it.isNotBlank() }
                ?: endpoint.lowercase()

        fun cooldownKey(endpoint: String, hasApiKey: Boolean): String =
            "${if (hasApiKey) "auth" else "anon"}|${extractHost(endpoint)}"

        /** Returns the shortest active host cooldown remaining in ms (0 if none active). */
        fun shortestCooldownRemainingMs(currentTimeMs: Long = System.currentTimeMillis()): Long {
            var best = Long.MAX_VALUE
            for ((k, until) in hostCooldowns) {
                val rem = until - currentTimeMs
                if (rem <= 0L) hostCooldowns.remove(k, until)
                else if (rem < best) best = rem
            }
            return if (best == Long.MAX_VALUE) 0L else best
        }

        /** Human-readable cooldown banner string for UI pills (null when no cloud host is locked). */
        fun activeCooldownSummary(currentTimeMs: Long = System.currentTimeMillis()): String? {
            var label: String? = null
            var best = Long.MAX_VALUE
            for ((k, until) in hostCooldowns) {
                val rem = until - currentTimeMs
                if (rem <= 0L) {
                    hostCooldowns.remove(k, until)
                } else if (rem < best) {
                    best = rem
                    val host = k.substringAfter('|')
                    label = when {
                        host.contains("kilo") -> "Kilo"
                        host.contains("llm7") -> "LLM7"
                        else -> host.substringBefore('.')
                    }
                }
            }
            if (label == null || best == Long.MAX_VALUE) return null
            val sec = (best / 1000L).coerceAtLeast(1L)
            val fmt = if (sec >= 60L) "${sec / 60L}m${(sec % 60L).toString().padStart(2, '0')}s" else "${sec}s"
            return "$label limit · $fmt"
        }

        /** Strips dangerous blind multi-taps and raw (500,500) defaults when a model lacks vision or box IDs in App Mode. */
        fun sanitizeLocalActions(actions: List<AgentAction>, gameMode: Boolean): List<AgentAction> {
            val first = actions.firstOrNull() ?: return listOf(AgentAction("wait", ms = 500L))
            return when (first.action) {
                "double_tap", "rapid_tap" -> {
                    if (first.box > 0) listOf(first.copy(action = "tap", count = 1, ms = 80L))
                    else if (gameMode) listOf(first)
                    else listOf(AgentAction("wait", ms = 400L, note = "blocked_blind_double_tap"))
                }
                "tap", "hold", "long_press" -> {
                    if (!gameMode && first.box <= 0) listOf(AgentAction("wait", ms = 400L, note = "need_box_id"))
                    else listOf(first.copy(count = 1))
                }
                else -> listOf(first)
            }
        }

        fun isPromotionOrAccountLimit(message: String, httpCode: Int = 0): Boolean {
            val l = message.lowercase()
            if (l.contains("promotion_model_limit_reached")) return true
            if (httpCode == 429 || l.contains("http 429") || l.contains("quota") || l.contains("allowance")) {
                return l.contains("sign up") ||
                    l.contains("signup") ||
                    l.contains("free token allowance") ||
                    l.contains("allowance has been reached") ||
                    l.contains("account limit") ||
                    l.contains("insufficient credits")
            }
            return false
        }

        fun isShortWindowLimit(message: String, httpCode: Int = 0): Boolean {
            val l = message.lowercase()
            return httpCode == 402 ||
                l.contains("free_limit") ||
                l.contains("every 45 seconds") ||
                l.contains("http 402")
        }

        fun isHostOnCooldown(
            endpoint: String,
            hasApiKey: Boolean,
            currentTimeMs: Long = System.currentTimeMillis()
        ): Boolean {
            val key = cooldownKey(endpoint, hasApiKey)
            val until = hostCooldowns[key] ?: return false
            if (currentTimeMs >= until) {
                hostCooldowns.remove(key, until)
                return false
            }
            return true
        }

        fun isNonRetryableError(message: String): Boolean {
            val l = message.lowercase()
            return l.contains("free kilo limit reached") ||
                l.contains("free cloud rate limit reached") ||
                l.contains("no vps url") ||
                l.contains("no custom api key") ||
                l.contains("not downloaded")
        }

        fun buildFriendlyLimitError(sawKiloLimit: Boolean): RuntimeException =
            RuntimeException(if (sawKiloLimit) FRIENDLY_KILO_LIMIT_MSG else FRIENDLY_CLOUD_LIMIT_MSG)
    }

    private val jsonMedia = "application/json; charset=utf-8".toMediaType()
    private val http = OkHttpClient.Builder()
        .connectionPool(ConnectionPool(6, 5, TimeUnit.MINUTES))
        .connectTimeout(6, TimeUnit.SECONDS)
        .readTimeout(12, TimeUnit.SECONDS)
        .writeTimeout(10, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .build()

    fun isEndpointOnCooldown(endpoint: String, hasApiKey: Boolean): Boolean =
        isHostOnCooldown(endpoint, hasApiKey, nowMs())

    private fun recordCooldown(endpoint: String, hasApiKey: Boolean, durationMs: Long) {
        val until = nowMs() + durationMs
        hostCooldowns[cooldownKey(endpoint, hasApiKey)] = until
    }

    private fun recordModelCooldown(endpoint: String, modelId: String, hasApiKey: Boolean, durationMs: Long) {
        modelCooldowns[modelCooldownKey(endpoint, modelId, hasApiKey)] = nowMs() + durationMs
    }

    private fun systemPrompt(gameMode: Boolean, hideOpen: Boolean, gameProfile: GameProfile? = null): String = if (gameMode) {
        buildString {
            append("Play this Android game FAST on a 0..1000 grid (0,0 top-left, 1000,1000 bottom-right). Boxes 1..N are labeled in top-left corners.\n")
            if (gameProfile != null) {
                append("GUIDE: ").append(gameProfile.controlsHint).append('\n')
            }
            append(
                """
                ZERO thinking. Never output done. If you see a PLAY/JOIN/START button, tap its exact center (x,y) FIRMLY once and wait 1500ms.
                MOVEMENT: NEVER single-tap the left joystick! Chain 2-3 move actions in "actions" with ms 1400-2200 to save API calls!
                Output ONLY valid JSON:
                {"actions":[{"action":"move","dir":"up","ms":1600},{"action":"move_jump","dir":"up","ms":1200}]}
                {"action":"move","dir":"up|down|left|right|up_left|up_right","ms":1600}
                {"action":"move_jump","dir":"up","ms":1400}
                {"action":"tap","x":500,"y":650}
                {"action":"tap","box":14}
                {"action":"rapid_tap","x":820,"y":760,"count":5,"ms":55}
                {"action":"hold","x":740,"y":580,"ms":1200}
                {"action":"swipe","x":650,"y":450,"x2":820,"y2":450,"ms":220}
                {"action":"key","key":"space|e|f|w|a|s|d","ms":1200}
                {"action":"wait","ms":1200}
                """.trimIndent()
            )
        }
    } else {
        val lines = mutableListOf(
            "Control Android ULTRA FAST using NUMBERED BOXES (1..N) shown on screen & UI list (or 0..1000 x,y).",
            "Your AI-only virtual keyboard & mouse are ALWAYS visible automatically on the AI frame.",
            "If you see a green PLAY button (Roblox/game menu), tap its exact center FIRMLY once (or box ID) and wait 1.5s for the game to load — do NOT hover or tap repeatedly while loading!",
            "ZERO thinking. NO prose. Output ONE JSON action only:",
            """{"action":"tap","box":3}""",
            """{"action":"tap","box":3,"sub_box":5}""",
            """{"action":"tap","x":500,"y":500}""",
            """{"action":"double_tap","box":3}""",
            """{"action":"hold","box":3,"ms":650}""",
            """{"action":"swipe","from_box":18,"to_box":6,"ms":180}""",
            """{"action":"type","text":"hello"}""",
            """{"action":"key","key":"back|home|recents|enter|backspace|space|esc"}""",
            """{"action":"macro","macro":"saved_name"}""",
            """{"action":"browse","query":"how to play ..."}""",
            """{"action":"shell","cmd":"device|screen|battery|memory|apps|games|ime"}"""
        )
        if (!hideOpen) {
            lines.add("""{"action":"open","app":"settings|chrome|youtube|whatsapp|camera|gmail|files|calculator|maps|roblox|minecraft|poppy"}""")
        }
        lines.add("""{"action":"wait","ms":300}""")
        lines.add("""{"action":"done","note":"ok"}""")
        lines.add(
            if (hideOpen) "Tap the matching numbered box (use sub_box 1..9 for small targets, or browse if unsure)."
            else "Use open ONLY if target app is not already APP. Prefer box IDs (and sub_box 1..9) for speed."
        )
        lines.joinToString("\n")
    }

    /** Compact prompt for on-device LiteRT-LM Vision models (image is attached alongside this prompt). */
    private fun compactLocalPrompt(
        gameMode: Boolean,
        hideOpen: Boolean,
        goal: String,
        activeApp: String,
        boxTable: String,
        history: List<String>,
        extraNote: String
    ): String = buildString {
        if (gameMode) {
            append("You see the game screenshot on a 0..1000 grid. Reply ONLY ONE JSON:\n")
            append("""{"action":"move","dir":"up","ms":1400} or {"action":"move_jump","dir":"up","ms":1200} or {"action":"tap","x":500,"y":650} or {"action":"key","key":"space"}""")
        } else {
            append("You see the Android screenshot with numbered boxes. Reply ONLY ONE JSON:\n")
            append("""{"action":"tap","box":2} or {"action":"tap","x":500,"y":500} or {"action":"swipe","from_box":10,"to_box":3} or {"action":"type","text":"hi"} or {"action":"key","key":"back"}""")
            if (!hideOpen) append(""" or {"action":"open","app":"settings"}""")
            append(""" or {"action":"done","note":"ok"}""")
        }
        append("\nGOAL: ").append(goal.take(160))
        if (activeApp.isNotBlank()) append("\nAPP: ").append(activeApp.substringAfterLast('.'))
        if (boxTable.isNotBlank()) {
            val trimmedBoxes = boxTable.split(" | ").take(16).joinToString(" | ") { it.take(22) }
            append("\nBOXES: ").append(trimmedBoxes)
        }
        if (history.isNotEmpty()) {
            append("\nLAST: ").append(history.takeLast(3).joinToString("->").take(80))
        }
        if (extraNote.isNotBlank()) {
            append("\nHINT: ").append(extraNote.take(100))
        }
        append("\nJSON:")
    }

    private fun normalizeCustomUrl(raw: String): String {
        val cleaned = raw.trim()
        if (cleaned.isEmpty()) return Prefs.DEFAULT_CUSTOM_URL
        return if (cleaned.startsWith("http://", ignoreCase = true) || cleaned.startsWith("https://", ignoreCase = true)) {
            cleaned
        } else {
            "https://$cleaned"
        }
    }

    private fun hasPhoneModelDownloaded(ctx: Context): Boolean = runCatching {
        LocalPhoneEngine.isDownloaded(ctx, ProviderCatalog.findPhoneModel(Prefs.getPhoneModel(ctx)))
    }.getOrDefault(false)

    private fun runCustomChat(
        ctx: Context,
        system: String,
        user: String,
        jpegBytes: ByteArray?,
        maxTokens: Int,
        temp: Double
    ): Triple<String, Long, String> {
        val url = normalizeCustomUrl(Prefs.getCustomUrl(ctx))
        val key = Prefs.getCustomKey(ctx).ifBlank {
            throw RuntimeException("No Custom API key set. Add your API key in Models → Custom API.")
        }
        val model = Prefs.getCustomModel(ctx)
        val (raw, dt) = openAiChat(
            url, key, model, system, user, jpegBytes,
            maxTokens = maxTokens, temp = temp, disableThinking = false
        )
        return Triple(raw, dt, model)
    }

    fun activeLabel(ctx: Context): String = when (Prefs.getProvider(ctx)) {
        ProviderType.KILO -> "Kilo · ${Prefs.getKiloModel(ctx).substringAfterLast('/')}"
        ProviderType.KEYLESS -> ProviderCatalog.findKeyless(Prefs.getKeylessModel(ctx)).label
        ProviderType.PHONE_LOCAL -> "Phone · ${ProviderCatalog.findPhoneModel(Prefs.getPhoneModel(ctx)).label}"
        ProviderType.OLLAMA -> "VPS · ${Prefs.getModel(ctx)}"
        ProviderType.CUSTOM -> "Custom · ${Prefs.getCustomModel(ctx).substringAfterLast('/')}"
    }

    fun supportsVision(ctx: Context): Boolean = when (Prefs.getProvider(ctx)) {
        ProviderType.KILO -> ProviderCatalog.findKilo(Prefs.getKiloModel(ctx)).supportsVision
        ProviderType.KEYLESS -> ProviderCatalog.findKeyless(Prefs.getKeylessModel(ctx)).supportsVision
        ProviderType.PHONE_LOCAL -> ProviderCatalog.findPhoneModel(Prefs.getPhoneModel(ctx)).supportsVision
        ProviderType.OLLAMA -> KeylessModels.supportsVision(Prefs.getModel(ctx))
        ProviderType.CUSTOM -> true
    }

    /**
     * Runs [fn] across [candidates], rotating immediately on HTTP 429/5xx, timeout, or bad reply.
     * Skips any endpoint currently on host cooldown without burning [maxAttempts].
     */
    fun <T> executeWithFailover(
        candidates: List<CloudPreset>,
        maxAttempts: Int = 5,
        hasApiKeyFor: (CloudPreset) -> Boolean = { false },
        fn: (CloudPreset) -> T
    ): Pair<T, CloudPreset> {
        var lastErr: Exception? = null
        var attempts = 0
        var skippedCooldown = 0
        var skippedHostLimit = false
        var sawKiloLimit = false
        var sawAnyLimit = false
        var sawNonLimitError = false
        val limit = maxAttempts.coerceAtLeast(1)

        for (c in candidates) {
            if (attempts >= limit) break
            val hasKey = hasApiKeyFor(c)
            val hostLimited = !hasKey && isEndpointOnCooldown(c.endpoint, hasApiKey = false)
            if (hostLimited || isModelOnCooldown(c.endpoint, c.id, nowMs(), hasApiKey = hasKey)) {
                skippedCooldown++
                if (hostLimited) {
                    skippedHostLimit = true
                    if (c.endpoint.contains("kilo.ai", ignoreCase = true)) sawKiloLimit = true
                }
                continue
            }
            attempts++
            try {
                return fn(c) to c
            } catch (e: Exception) {
                lastErr = e
                val httpEx = e as? HttpProviderException
                val httpCode = httpEx?.code ?: 0
                val inspectText = httpEx?.rawBody ?: e.message.orEmpty()
                val retryAfterMs = (httpEx?.retryAfterMs ?: 0L).coerceIn(0L, 10L * 60L * 1000L)
                val isKilo = c.endpoint.contains("kilo.ai", ignoreCase = true)

                if (isPromotionOrAccountLimit(inspectText, httpCode)) {
                    sawAnyLimit = true
                    if (isKilo && !hasKey) sawKiloLimit = true
                    if (!hasKey) {
                        recordCooldown(
                            c.endpoint,
                            hasApiKey = false,
                            durationMs = if (retryAfterMs > 0L) retryAfterMs else PROMOTION_COOLDOWN_MS
                        )
                    } else {
                        recordModelCooldown(
                            c.endpoint, c.id, hasApiKey = true,
                            durationMs = if (retryAfterMs > 0L) retryAfterMs else FREE_WINDOW_COOLDOWN_MS
                        )
                    }
                } else if (isShortWindowLimit(inspectText, httpCode)) {
                    sawAnyLimit = true
                    if (!hasKey) {
                        recordCooldown(
                            c.endpoint,
                            hasApiKey = false,
                            durationMs = if (retryAfterMs > 0L) retryAfterMs else FREE_WINDOW_COOLDOWN_MS
                        )
                    }
                } else if (httpCode in listOf(502, 503, 504) || e is java.net.SocketTimeoutException) {
                    sawNonLimitError = true
                    recordModelCooldown(c.endpoint, c.id, hasApiKey = hasKey, durationMs = MODEL_ERROR_COOLDOWN_MS)
                } else if (httpCode == 429) {
                    sawAnyLimit = true
                    if (isKilo && !hasKey && inspectText.contains("promotion", ignoreCase = true)) {
                        sawKiloLimit = true
                        recordCooldown(c.endpoint, hasApiKey = false, durationMs = PROMOTION_COOLDOWN_MS)
                    } else {
                        recordModelCooldown(
                            c.endpoint, c.id, hasApiKey = hasKey,
                            durationMs = if (retryAfterMs > 0L) retryAfterMs else FREE_WINDOW_COOLDOWN_MS
                        )
                    }
                } else {
                    sawNonLimitError = true
                }
            }
        }

        if (sawKiloLimit && !sawNonLimitError) {
            throw buildFriendlyLimitError(sawKiloLimit = true)
        }
        if (sawAnyLimit && !sawNonLimitError) {
            throw buildFriendlyLimitError(sawKiloLimit)
        }
        if (skippedHostLimit && attempts == 0) {
            throw buildFriendlyLimitError(sawKiloLimit)
        }
        if (skippedCooldown > 0 && attempts == 0) {
            throw RuntimeException("All cloud models are cooling down for a few seconds — retry shortly or switch model.")
        }
        throw lastErr ?: RuntimeException("All providers failed")
    }

    fun chat(ctx: Context, message: String): Pair<String, Long> {
        val selected = Prefs.getProvider(ctx)
        val hasCustomKey = Prefs.getCustomKey(ctx).isNotBlank()
        val kiloKey = Prefs.getKiloKey(ctx).ifBlank { null }
        val decision = if (Prefs.isSmartRouterEnabled(ctx) && (selected == ProviderType.KEYLESS || selected == ProviderType.KILO)) {
            SmartRouter.choose(
                ctx = ctx,
                requireVision = false,
                hasCustomKey = hasCustomKey,
                hasKiloKey = kiloKey != null,
                hasDownloadedPhone = hasPhoneModelDownloaded(ctx),
                hasVps = Prefs.getVpsUrl(ctx).isNotEmpty()
            )
        } else null

        val effectiveProvider = decision?.provider ?: selected
        val chatSys = "You are SkyDroid, an ultra-concise Android AI assistant. NO thinking. Answer directly in 1-3 short sentences."

        return when (effectiveProvider) {
            ProviderType.CUSTOM -> {
                val (reply, dt, model) = runCustomChat(ctx, chatSys, message, null, 180, temp = 0.2)
                val tag = if (selected == ProviderType.CUSTOM) reply else "$reply\n\n[via Custom · ${model.substringAfterLast('/')}]"
                tag to dt
            }
            ProviderType.KILO -> {
                val primary = ProviderCatalog.findKilo(decision?.modelId ?: Prefs.getKiloModel(ctx))
                val chain = if (kiloKey != null) listOf(primary) else ProviderCatalog.failoverChain(primary, requireVision = true)
                val (res, used) = executeWithFailover(
                    chain,
                    hasApiKeyFor = { p -> kiloKey != null && p.endpoint == ProviderCatalog.KILO_BASE }
                ) { p ->
                    val k = if (p.endpoint == ProviderCatalog.KILO_BASE) kiloKey else p.apiKeyPlaceholder
                    openAiChat(p.endpoint, k, p.id, chatSys, message, null, 180, temp = 0.2, disableThinking = true)
                }
                val tag = if (used.id == primary.id) res.first else "${res.first}\n\n[via ${used.label}]"
                tag to res.second
            }
            ProviderType.KEYLESS -> {
                val primary = ProviderCatalog.findKeyless(decision?.modelId ?: Prefs.getKeylessModel(ctx))
                val chain = ProviderCatalog.failoverChain(primary, requireVision = true)
                val (res, used) = executeWithFailover(chain) { p ->
                    openAiChat(p.endpoint, p.apiKeyPlaceholder, p.id, chatSys, message, null, 180, temp = 0.2, disableThinking = true)
                }
                val tag = if (used.id == primary.id) res.first else "${res.first}\n\n[via ${used.label}]"
                tag to res.second
            }
            ProviderType.PHONE_LOCAL -> {
                val preset = ProviderCatalog.findPhoneModel(Prefs.getPhoneModel(ctx))
                LocalPhoneEngine.generate(
                    ctx = ctx,
                    preset = preset,
                    prompt = message,
                    jpegBytes = null,
                    systemPrompt = chatSys,
                    deterministic = false
                )
            }
            ProviderType.OLLAMA -> {
                val url = Prefs.getVpsUrl(ctx)
                if (url.isEmpty()) throw RuntimeException("Set your VPS URL in Models → Ollama VPS or switch to Keyless Cloud.")
                ollama.chat(url, Prefs.getModel(ctx), Prefs.getThreads(ctx), message)
            }
        }
    }

    fun nextActions(
        ctx: Context,
        gameMode: Boolean,
        goal: String,
        jpegBytes: ByteArray?,
        history: List<String>,
        uiHints: String,
        extraNote: String,
        activeApp: String,
        gameProfile: GameProfile? = null,
        deviceContext: String = "",
        boxTable: String = ""
    ): ActionBatch {
        val selected = Prefs.getProvider(ctx)
        val hasCustomKey = Prefs.getCustomKey(ctx).isNotBlank()
        val kiloKey = Prefs.getKiloKey(ctx).ifBlank { null }
        val decision = if (Prefs.isSmartRouterEnabled(ctx) && (selected == ProviderType.KEYLESS || selected == ProviderType.KILO)) {
            SmartRouter.choose(
                ctx = ctx,
                requireVision = true,
                hasCustomKey = hasCustomKey,
                hasKiloKey = kiloKey != null,
                hasDownloadedPhone = hasPhoneModelDownloaded(ctx),
                hasVps = Prefs.getVpsUrl(ctx).isNotEmpty()
            )
        } else null

        val provider = decision?.provider ?: selected
        if (provider == ProviderType.OLLAMA) {
            val url = Prefs.getVpsUrl(ctx)
            if (url.isEmpty()) throw RuntimeException("No VPS URL configured.")
            val combinedHint = buildString {
                if (deviceContext.isNotBlank()) append("PHONE: ").append(deviceContext).append('\n')
                if (gameMode && gameProfile != null) append("GAME: ").append(gameProfile.controlsHint).append('\n')
                if (boxTable.isNotBlank()) append("BOXES: ").append(boxTable).append('\n')
                if (extraNote.isNotBlank()) append(extraNote)
            }.trim()
            val (actions, raw, dt) = ollama.nextActions(
                url,
                Prefs.getModel(ctx),
                Prefs.getThreads(ctx),
                gameMode,
                goal,
                jpegBytes,
                history,
                uiHints,
                combinedHint,
                activeApp
            )
            return ActionBatch(actions, raw, dt, Prefs.getModel(ctx))
        }

        val hideOpen = !gameMode && extraNote.contains("ALREADY", ignoreCase = true)

        if (provider == ProviderType.PHONE_LOCAL) {
            val preset = ProviderCatalog.findPhoneModel(Prefs.getPhoneModel(ctx))
            val localPrompt = compactLocalPrompt(gameMode, hideOpen, goal, activeApp, boxTable, history, extraNote)
            val localSys = systemPrompt(gameMode, hideOpen, gameProfile)
            val (raw, dt) = LocalPhoneEngine.generate(
                ctx = ctx,
                preset = preset,
                prompt = localPrompt,
                jpegBytes = jpegBytes,
                systemPrompt = localSys,
                deterministic = true
            )
            val parsed = ollama.parseActions(raw)
            val actions = if (jpegBytes != null && jpegBytes.isNotEmpty()) parsed else sanitizeLocalActions(parsed, gameMode)
            return ActionBatch(actions, raw.take(140), dt, "${preset.label} · Vision")
        }

        val sys = systemPrompt(gameMode, hideOpen, gameProfile)
        val user = buildString {
            append("GOAL: ").append(goal)
            if (!gameMode && deviceContext.isNotBlank()) append("\nPHONE: ").append(deviceContext)
            if (activeApp.isNotBlank()) append("\nAPP: ").append(activeApp)
            if (boxTable.isNotBlank()) append("\nBOXES: ").append(boxTable)
            if (uiHints.isNotBlank()) append("\nUI: ").append(uiHints)
            if (history.isNotEmpty()) append("\nRECENT: ").append(history.takeLast(4).joinToString("->"))
            if (extraNote.isNotBlank()) append("\nHINT: ").append(extraNote)
        }

        if (provider == ProviderType.CUSTOM) {
            val (raw, dt, model) = runCustomChat(ctx, sys, user, jpegBytes, maxTokens = 450, temp = 0.0)
            val parsed = ollama.parseActions(raw)
            return ActionBatch(parsed, raw.take(140), dt, "Custom · ${model.substringAfterLast('/')}")
        }

        val activeKiloKey = if (provider == ProviderType.KILO) kiloKey else null
        val primary = if (provider == ProviderType.KILO) {
            ProviderCatalog.findKilo(decision?.modelId ?: Prefs.getKiloModel(ctx))
        } else {
            ProviderCatalog.findKeyless(decision?.modelId ?: Prefs.getKeylessModel(ctx))
        }
        val chain = if (activeKiloKey != null) {
            val siblings = ProviderCatalog.KILO_MODELS.filter { it.supportsVision }
            (listOf(primary) + siblings).distinctBy { "${it.endpoint}|${it.id}" }
        } else {
            ProviderCatalog.failoverChain(primary, requireVision = true)
        }

        val (batch, _) = executeWithFailover(
            chain,
            maxAttempts = 6,
            hasApiKeyFor = { p -> activeKiloKey != null && p.endpoint == ProviderCatalog.KILO_BASE }
        ) { p ->
            val key = if (p.endpoint == ProviderCatalog.KILO_BASE) activeKiloKey else p.apiKeyPlaceholder
            val img = if (p.supportsVision) jpegBytes else null
            val (raw, dt) = openAiChat(
                p.endpoint, key, p.id, sys, user, img,
                maxTokens = 450, temp = 0.0, disableThinking = true
            )
            val parsed = ollama.parseActions(raw)
            ActionBatch(parsed, raw.take(140), dt, p.label)
        }
        return batch
    }

    private fun openAiChat(
        endpoint: String,
        bearerKey: String?,
        model: String,
        system: String,
        user: String,
        jpegBytes: ByteArray?,
        maxTokens: Int,
        temp: Double = 0.2,
        disableThinking: Boolean = false
    ): Pair<String, Long> {
        val userContent: Any = if (jpegBytes != null && jpegBytes.isNotEmpty()) {
            val b64 = Base64.encodeToString(jpegBytes, Base64.NO_WRAP)
            JSONArray().apply {
                put(JSONObject().put("type", "text").put("text", user))
                put(
                    JSONObject().put("type", "image_url").put(
                        "image_url",
                        JSONObject().put("url", "data:image/jpeg;base64,$b64")
                    )
                )
            }
        } else user

        val supportsReasoningFlag = disableThinking &&
            (endpoint.contains("kilo.ai") || endpoint.contains("openrouter.ai"))

        val t0 = System.currentTimeMillis()
        var respTriple = executeOpenAiCall(endpoint, bearerKey, model, system, userContent, maxTokens, temp, supportsReasoningFlag)
        if (supportsReasoningFlag && (respTriple.first == 400 || respTriple.first == 422)) {
            if (respTriple.second.contains("reasoning", ignoreCase = true)) {
                respTriple = executeOpenAiCall(endpoint, bearerKey, model, system, userContent, maxTokens, temp, includeNoReasoning = false)
            }
        }

        val (code, raw, retryAfterMs) = respTriple
        if (code !in 200..299) {
            throw HttpProviderException(code, model, endpoint, raw, retryAfterMs)
        }
        if (!raw.trimStart().startsWith("{")) {
            throw RuntimeException("Non-JSON HTTP reply ($model)")
        }
        val obj = JSONObject(raw)
        val msg = obj.optJSONArray("choices")?.optJSONObject(0)?.optJSONObject("message")
        val rawContent = msg?.optString("content").orEmpty()
            .takeIf { it.isNotBlank() && it != "null" }
            ?: msg?.optString("reasoning").orEmpty()
        val content = rawContent.replace(Regex("(?is)<think>.*?</think>"), "").trim()
        if (content.isBlank() || content == "null") {
            throw RuntimeException("Empty reply ($model)")
        }
        return content to (System.currentTimeMillis() - t0)
    }

    private fun executeOpenAiCall(
        endpoint: String,
        bearerKey: String?,
        model: String,
        system: String,
        userContent: Any,
        maxTokens: Int,
        temp: Double,
        includeNoReasoning: Boolean
    ): Triple<Int, String, Long> {
        val payload = JSONObject().apply {
            put("model", model)
            put("max_tokens", maxTokens)
            put("temperature", temp)
            if (includeNoReasoning) {
                put("reasoning", JSONObject().put("enabled", false).put("exclude", true))
            }
            put("messages", JSONArray().apply {
                put(JSONObject().put("role", "system").put("content", system))
                put(JSONObject().put("role", "user").put("content", userContent))
            })
        }

        val rb = Request.Builder()
            .url(endpoint)
            .header("Content-Type", "application/json")
            .header("User-Agent", "SkyDroid/3.9")
            .post(payload.toString().toRequestBody(jsonMedia))
        if (!bearerKey.isNullOrBlank()) {
            rb.header("Authorization", "Bearer $bearerKey")
        }
        http.newCall(rb.build()).execute().use { resp ->
            val retrySec = resp.header("Retry-After")?.trim()?.toLongOrNull() ?: 0L
            val retryMs = if (retrySec > 0L) (retrySec * 1000L).coerceAtMost(10L * 60L * 1000L) else 0L
            return Triple(resp.code, resp.body?.string().orEmpty(), retryMs)
        }
    }
}
