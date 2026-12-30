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
import java.util.concurrent.TimeUnit

data class ActionBatch(
    val actions: List<AgentAction>,
    val raw: String,
    val latencyMs: Long,
    val modelUsed: String
)

/**
 * Unified AI client with AUTOMATIC INSTANT FAILOVER across live free models:
 * If any free cloud model hits HTTP 429/500/502/503/504, timeout, or non-JSON,
 * it immediately rotates to the next working model (and optional VPS fallback).
 */
class AiClient(private val ollama: OllamaClient = OllamaClient()) {
    private val jsonMedia = "application/json; charset=utf-8".toMediaType()
    private val http = OkHttpClient.Builder()
        .connectionPool(ConnectionPool(6, 5, TimeUnit.MINUTES))
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(28, TimeUnit.SECONDS)
        .writeTimeout(15, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .build()

    private fun systemPrompt(gameMode: Boolean, hideOpen: Boolean, gameProfile: GameProfile? = null): String = if (gameMode) {
        buildString {
            append("Play this Android game ULTRA FAST. Screen is mapped into NUMBERED BOXES (1..24) + 0..1000 grid.\n")
            if (gameProfile != null) {
                append("GAME GUIDE: ").append(gameProfile.controlsHint).append('\n')
            }
            append(
                """
                Prefer shortest BOX JSON for speed (exact x,y also allowed). ZERO thinking. Never output done:
                {"action":"tap","box":14}
                {"actions":[{"action":"tap","box":14},{"action":"tap","box":18}]}
                {"action":"rapid_tap","box":14,"count":6,"ms":55}
                {"action":"hold","box":17,"ms":500}
                {"action":"swipe","from_box":18,"to_box":10,"ms":160}
                {"action":"tap","x":820,"y":760}
                {"action":"key","key":"w|a|s|d|up|down|left|right|space|e|f|q|shift|1|2|3","ms":320}
                {"action":"shell","cmd":"device|screen|battery|games"}
                """.trimIndent()
            )
        }
    } else {
        val lines = mutableListOf(
            "Control Android ULTRA FAST using NUMBERED BOXES (1..N) shown on screen & UI list (or 0..1000 x,y).",
            "ZERO thinking. NO prose. Output ONE JSON action only:",
            """{"action":"tap","box":3}""",
            """{"action":"tap","x":500,"y":500}""",
            """{"action":"double_tap","box":3}""",
            """{"action":"hold","box":3,"ms":650}""",
            """{"action":"swipe","from_box":18,"to_box":6,"ms":180}""",
            """{"action":"type","text":"hello"}""",
            """{"action":"key","key":"back|home|recents|enter|backspace|space|esc"}""",
            """{"action":"shell","cmd":"device|screen|battery|memory|apps|games|ime"}"""
        )
        if (!hideOpen) {
            lines.add("""{"action":"open","app":"settings|chrome|youtube|whatsapp|camera|gmail|files|calculator|maps|roblox|minecraft|poppy"}""")
        }
        lines.add("""{"action":"wait","ms":300}""")
        lines.add("""{"action":"done","note":"ok"}""")
        lines.add(
            if (hideOpen) "Tap the matching numbered box."
            else "Use open ONLY if target app is not already APP. Prefer box IDs for speed."
        )
        lines.joinToString("\n")
    }

    fun activeLabel(ctx: Context): String = when (Prefs.getProvider(ctx)) {
        ProviderType.KILO -> "Kilo · ${Prefs.getKiloModel(ctx).substringAfterLast('/')}"
        ProviderType.KEYLESS -> ProviderCatalog.findKeyless(Prefs.getKeylessModel(ctx)).label
        ProviderType.PHONE_LOCAL -> "Phone · ${ProviderCatalog.findPhoneModel(Prefs.getPhoneModel(ctx)).label}"
        ProviderType.OLLAMA -> "VPS · ${Prefs.getModel(ctx)}"
    }

    fun supportsVision(ctx: Context): Boolean = when (Prefs.getProvider(ctx)) {
        ProviderType.KILO -> ProviderCatalog.findKilo(Prefs.getKiloModel(ctx)).supportsVision
        ProviderType.KEYLESS -> ProviderCatalog.findKeyless(Prefs.getKeylessModel(ctx)).supportsVision
        ProviderType.PHONE_LOCAL -> false
        ProviderType.OLLAMA -> KeylessModels.supportsVision(Prefs.getModel(ctx))
    }

    /** Runs [fn] across [candidates], rotating immediately on HTTP 429/5xx, timeout, or bad reply. */
    fun <T> executeWithFailover(
        candidates: List<CloudPreset>,
        maxAttempts: Int = 5,
        fn: (CloudPreset) -> T
    ): Pair<T, CloudPreset> {
        var lastErr: Exception? = null
        val limit = minOf(candidates.size, maxAttempts.coerceAtLeast(1))
        for (i in 0 until limit) {
            val c = candidates[i]
            try {
                return fn(c) to c
            } catch (e: Exception) {
                lastErr = e
            }
        }
        throw lastErr ?: RuntimeException("All providers failed")
    }

    fun chat(ctx: Context, message: String): Pair<String, Long> = when (Prefs.getProvider(ctx)) {
        ProviderType.KILO -> {
            val primary = ProviderCatalog.findKilo(Prefs.getKiloModel(ctx))
            val key = Prefs.getKiloKey(ctx).ifBlank { null }
            val chain = if (key != null) listOf(primary) else ProviderCatalog.failoverChain(primary, requireVision = false)
            val (res, used) = executeWithFailover(chain) { p ->
                val k = if (p.endpoint == ProviderCatalog.KILO_BASE) key else p.apiKeyPlaceholder
                openAiChat(
                    p.endpoint, k, p.id,
                    "You are SkyDroid, an ultra-concise Android AI assistant. NO thinking. Answer directly in 1-3 short sentences.",
                    message, null, 180, temp = 0.2, disableThinking = true
                )
            }
            val tag = if (used.id == primary.id) res.first else "${res.first}\n\n[via ${used.label}]"
            tag to res.second
        }
        ProviderType.KEYLESS -> {
            val primary = ProviderCatalog.findKeyless(Prefs.getKeylessModel(ctx))
            val chain = ProviderCatalog.failoverChain(primary, requireVision = false)
            val (res, used) = executeWithFailover(chain) { p ->
                openAiChat(
                    p.endpoint, p.apiKeyPlaceholder, p.id,
                    "You are SkyDroid, an ultra-concise Android AI assistant. NO thinking. Answer directly in 1-3 short sentences.",
                    message, null, 180, temp = 0.2, disableThinking = true
                )
            }
            val tag = if (used.id == primary.id) res.first else "${res.first}\n\n[via ${used.label}]"
            tag to res.second
        }
        ProviderType.PHONE_LOCAL -> {
            val preset = ProviderCatalog.findPhoneModel(Prefs.getPhoneModel(ctx))
            LocalPhoneEngine.generate(ctx, preset, "Answer briefly: $message")
        }
        ProviderType.OLLAMA -> {
            val url = Prefs.getVpsUrl(ctx)
            if (url.isEmpty()) throw RuntimeException("Set your VPS URL in Models → Ollama VPS or switch to Keyless Cloud.")
            ollama.chat(url, Prefs.getModel(ctx), Prefs.getThreads(ctx), message)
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
        val provider = Prefs.getProvider(ctx)
        if (provider == ProviderType.OLLAMA) {
            val url = Prefs.getVpsUrl(ctx)
            if (url.isEmpty()) throw RuntimeException("No VPS URL configured.")
            val combinedHint = buildString {
                if (deviceContext.isNotBlank()) append("PHONE: ").append(deviceContext).append('\n')
                if (gameMode && gameProfile != null) append("GAME: ").append(gameProfile.controlsHint).append('\n')
                if (boxTable.isNotBlank()) append("BOXES: ").append(boxTable).append('\n')
                if (extraNote.isNotBlank()) append(extraNote)
            }.trim()
            val (act, raw, dt) = ollama.nextAction(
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
            val actions = runCatching { ollama.parseActions(raw) }.getOrElse { listOf(act) }
            return ActionBatch(actions, raw, dt, Prefs.getModel(ctx))
        }

        val hideOpen = !gameMode && extraNote.contains("ALREADY", ignoreCase = true)
        val sys = systemPrompt(gameMode, hideOpen, gameProfile)
        val user = buildString {
            append("GOAL: ").append(goal)
            if (deviceContext.isNotBlank()) append("\nPHONE: ").append(deviceContext)
            if (activeApp.isNotBlank()) append("\nAPP: ").append(activeApp)
            if (boxTable.isNotBlank()) append("\nBOXES: ").append(boxTable)
            if (uiHints.isNotBlank()) append("\nUI: ").append(uiHints)
            if (history.isNotEmpty()) append("\nRECENT: ").append(history.takeLast(4).joinToString("->"))
            if (extraNote.isNotBlank()) append("\nHINT: ").append(extraNote)
        }

        if (provider == ProviderType.PHONE_LOCAL) {
            val preset = ProviderCatalog.findPhoneModel(Prefs.getPhoneModel(ctx))
            val (raw, dt) = LocalPhoneEngine.generate(ctx, preset, "$sys\n\n$user\nJSON:")
            return ActionBatch(ollama.parseActions(raw), raw.take(140), dt, preset.label)
        }

        val requireVision = jpegBytes != null && jpegBytes.isNotEmpty()
        val kiloKey = if (provider == ProviderType.KILO) Prefs.getKiloKey(ctx).ifBlank { null } else null
        val primary = if (provider == ProviderType.KILO) {
            ProviderCatalog.findKilo(Prefs.getKiloModel(ctx))
        } else {
            ProviderCatalog.findKeyless(Prefs.getKeylessModel(ctx))
        }
        val chain = if (kiloKey != null) {
            listOf(primary)
        } else {
            ProviderCatalog.failoverChain(primary, requireVision)
        }

        val (batch, _) = executeWithFailover(chain, maxAttempts = 5) { p ->
            val key = if (p.endpoint == ProviderCatalog.KILO_BASE) kiloKey else p.apiKeyPlaceholder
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
        var respPair = executeOpenAiCall(endpoint, bearerKey, model, system, userContent, maxTokens, temp, supportsReasoningFlag)
        if (supportsReasoningFlag && (respPair.first == 400 || respPair.first == 422)) {
            if (respPair.second.contains("reasoning", ignoreCase = true)) {
                respPair = executeOpenAiCall(endpoint, bearerKey, model, system, userContent, maxTokens, temp, includeNoReasoning = false)
            }
        }

        val (code, raw) = respPair
        if (code !in 200..299) {
            throw RuntimeException("HTTP $code ($model): ${raw.take(120)}")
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
    ): Pair<Int, String> {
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
            .header("User-Agent", "SkyDroid/3.1")
            .post(payload.toString().toRequestBody(jsonMedia))
        if (!bearerKey.isNullOrBlank()) {
            rb.header("Authorization", "Bearer $bearerKey")
        }
        http.newCall(rb.build()).execute().use { resp ->
            return resp.code to resp.body?.string().orEmpty()
        }
    }
}
