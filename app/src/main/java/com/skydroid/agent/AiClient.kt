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

/**
 * Unified AI client supporting all 4 SkyDroid providers:
 * 1) Kilo API (keyless free models OR optional API key for 480+ models)
 * 2) Keyless Cloud (10 verified non-local, non-VPS models: LLM7, Kilo, Pollinations)
 * 3) Phone Local AI (on-device MediaPipe tasks-genai — zero internet, zero VPS)
 * 4) Self-hosted Ollama VPS
 */
class AiClient(private val ollama: OllamaClient = OllamaClient()) {
    private val jsonMedia = "application/json; charset=utf-8".toMediaType()
    private val http = OkHttpClient.Builder()
        .connectionPool(ConnectionPool(6, 5, TimeUnit.MINUTES))
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .writeTimeout(20, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .build()

    private fun systemPrompt(gameMode: Boolean, hideOpen: Boolean): String = if (gameMode) {
        """
Play this Android game using your AI-only virtual mouse & keyboard on the 0..1000 grid.
NO thinking. Never output done. Output ONE JSON action:
{"action":"tap","x":820,"y":760}
{"action":"rapid_tap","x":820,"y":760,"count":5,"ms":55}
{"action":"hold","x":200,"y":760,"ms":600}
{"action":"swipe","x":500,"y":700,"x2":500,"y2":250,"ms":160}
{"action":"dual","x":200,"y":760,"x2":820,"y2":760,"ms":450}
{"action":"key","key":"w|a|s|d|up|down|left|right|space|fire","ms":400}
{"action":"wait","ms":150}
""".trimIndent()
    } else {
        val lines = mutableListOf(
            "Control Android on a 0..1000 grid (0,0 top-left, 1000,1000 bottom-right).",
            "NO thinking. Output ONE JSON action only:",
            """{"action":"tap","x":500,"y":500}""",
            """{"action":"double_tap","x":500,"y":500}""",
            """{"action":"rapid_tap","x":500,"y":500,"count":4,"ms":60}""",
            """{"action":"hold","x":500,"y":500,"ms":700}""",
            """{"action":"swipe","x":500,"y":800,"x2":500,"y2":250,"ms":200}""",
            """{"action":"type","text":"hello"}""",
            """{"action":"key","key":"back|home|recents|enter|backspace|space"}"""
        )
        if (!hideOpen) {
            lines.add("""{"action":"open","app":"settings|chrome|youtube|whatsapp|camera|gmail|files|calculator|maps"}""")
        }
        lines.add("""{"action":"wait","ms":400}""")
        lines.add("""{"action":"done","note":"ok"}""")
        lines.add(
            if (hideOpen) "Tap the exact UI coordinates."
            else "Use open ONLY if the target app is not already the current APP. Otherwise tap exact UI coordinates."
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
        ProviderType.PHONE_LOCAL -> false // MediaPipe tasks-genai text-only Fast-UI mode
        ProviderType.OLLAMA -> KeylessModels.supportsVision(Prefs.getModel(ctx))
    }

    fun chat(ctx: Context, message: String): Pair<String, Long> = when (Prefs.getProvider(ctx)) {
        ProviderType.KILO -> {
            val preset = ProviderCatalog.findKilo(Prefs.getKiloModel(ctx))
            val key = Prefs.getKiloKey(ctx).ifBlank { null }
            openAiChat(preset.endpoint, key, preset.id, "You are SkyDroid, a fast concise Android AI assistant.", message, null, 256)
        }
        ProviderType.KEYLESS -> {
            val preset = ProviderCatalog.findKeyless(Prefs.getKeylessModel(ctx))
            openAiChat(preset.endpoint, preset.apiKeyPlaceholder, preset.id, "You are SkyDroid, a fast concise Android AI assistant.", message, null, 256)
        }
        ProviderType.PHONE_LOCAL -> {
            val preset = ProviderCatalog.findPhoneModel(Prefs.getPhoneModel(ctx))
            LocalPhoneEngine.generate(ctx, preset, "Answer briefly: $message")
        }
        ProviderType.OLLAMA -> {
            val url = Prefs.getVpsUrl(ctx)
            if (url.isEmpty()) throw RuntimeException("Set your VPS URL in Models → Ollama VPS or switch to Kilo / Keyless Cloud.")
            ollama.chat(url, Prefs.getModel(ctx), Prefs.getThreads(ctx), message)
        }
    }

    fun nextAction(
        ctx: Context,
        gameMode: Boolean,
        goal: String,
        jpegBytes: ByteArray?,
        history: List<String>,
        uiHints: String,
        extraNote: String,
        activeApp: String
    ): Triple<AgentAction, String, Long> {
        val provider = Prefs.getProvider(ctx)
        if (provider == ProviderType.OLLAMA) {
            val url = Prefs.getVpsUrl(ctx)
            if (url.isEmpty()) throw RuntimeException("No VPS URL configured.")
            return ollama.nextAction(
                url,
                Prefs.getModel(ctx),
                Prefs.getThreads(ctx),
                gameMode,
                goal,
                jpegBytes,
                history,
                uiHints,
                extraNote,
                activeApp
            )
        }

        val hideOpen = !gameMode && extraNote.contains("ALREADY", ignoreCase = true)
        val sys = systemPrompt(gameMode, hideOpen)
        val user = buildString {
            append("GOAL: ").append(goal)
            if (activeApp.isNotBlank()) append("\nAPP: ").append(activeApp)
            if (uiHints.isNotBlank()) append("\nUI: ").append(uiHints)
            if (history.isNotEmpty()) append("\nRECENT: ").append(history.takeLast(4).joinToString("->"))
            if (extraNote.isNotBlank()) append("\nHINT: ").append(extraNote)
        }

        val (raw, dt) = when (provider) {
            ProviderType.KILO -> {
                val preset = ProviderCatalog.findKilo(Prefs.getKiloModel(ctx))
                val key = Prefs.getKiloKey(ctx).ifBlank { null }
                val img = if (preset.supportsVision) jpegBytes else null
                openAiChat(preset.endpoint, key, preset.id, sys, user, img, 300, temp = 0.0)
            }
            ProviderType.KEYLESS -> {
                val preset = ProviderCatalog.findKeyless(Prefs.getKeylessModel(ctx))
                val img = if (preset.supportsVision) jpegBytes else null
                openAiChat(preset.endpoint, preset.apiKeyPlaceholder, preset.id, sys, user, img, 300, temp = 0.0)
            }
            ProviderType.PHONE_LOCAL -> {
                val preset = ProviderCatalog.findPhoneModel(Prefs.getPhoneModel(ctx))
                LocalPhoneEngine.generate(ctx, preset, "$sys\n\n$user\nJSON:")
            }
            ProviderType.OLLAMA -> error("unreachable")
        }
        return Triple(ollama.parseAction(raw), raw.take(140), dt)
    }

    /** Calls any OpenAI-compatible /chat/completions endpoint with 1 retry on transient 5xx. */
    private fun openAiChat(
        endpoint: String,
        bearerKey: String?,
        model: String,
        system: String,
        user: String,
        jpegBytes: ByteArray?,
        maxTokens: Int,
        temp: Double = 0.2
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

        val payload = JSONObject().apply {
            put("model", model)
            put("max_tokens", maxTokens)
            put("temperature", temp)
            put("messages", JSONArray().apply {
                put(JSONObject().put("role", "system").put("content", system))
                put(JSONObject().put("role", "user").put("content", userContent))
            })
        }

        val t0 = System.currentTimeMillis()
        var lastErr = "Request failed"
        for (attempt in 0..1) {
            val rb = Request.Builder()
                .url(endpoint)
                .header("Content-Type", "application/json")
                .header("User-Agent", "SkyDroid/3.0")
                .post(payload.toString().toRequestBody(jsonMedia))
            if (!bearerKey.isNullOrBlank()) {
                rb.header("Authorization", "Bearer $bearerKey")
            }
            http.newCall(rb.build()).execute().use { resp ->
                val raw = resp.body?.string().orEmpty()
                if (resp.isSuccessful) {
                    val obj = JSONObject(raw)
                    val msg = obj.optJSONArray("choices")?.optJSONObject(0)?.optJSONObject("message")
                    val content = msg?.optString("content").orEmpty()
                        .takeIf { it.isNotBlank() && it != "null" }
                        ?: msg?.optString("reasoning").orEmpty()
                    if (content.isBlank() || content == "null") {
                        throw RuntimeException("Empty reply from $model")
                    }
                    return content.trim() to (System.currentTimeMillis() - t0)
                }
                lastErr = "HTTP ${resp.code}: ${raw.take(160)}"
                if (attempt == 0 && resp.code in listOf(500, 502, 503, 504)) {
                    Thread.sleep(600L)
                    return@use
                }
                throw RuntimeException(lastErr)
            }
        }
        throw RuntimeException(lastErr)
    }
}
