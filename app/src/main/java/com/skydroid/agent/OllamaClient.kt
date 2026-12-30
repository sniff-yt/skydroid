package com.skydroid.agent

import android.util.Base64
import okhttp3.ConnectionPool
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

data class AgentAction(
    val action: String,
    val x: Float = 500f,
    val y: Float = 500f,
    val x2: Float = 500f,
    val y2: Float = 250f,
    val text: String = "",
    val key: String = "",
    val app: String = "",
    val ms: Long = 350L,
    val count: Int = 1,
    val note: String = "",
    val box: Int = -1,
    val fromBox: Int = -1,
    val toBox: Int = -1
)

data class AutoConfigResult(
    val ok: Boolean,
    val vpsUrl: String,
    val model: String,
    val latencyMs: Long,
    val message: String,
    val pulled: Boolean = false
)

class OllamaClient {
    private val jsonMedia = "application/json; charset=utf-8".toMediaType()
    private val pool = ConnectionPool(4, 5, TimeUnit.MINUTES)

    private val http = OkHttpClient.Builder()
        .connectionPool(pool)
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .writeTimeout(25, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .addInterceptor { chain ->
            val req = chain.request().newBuilder()
                .header("X-Pinggy-No-Screen", "1")
                .header("ngrok-skip-browser-warning", "1")
                .header("Bypass-Tunnel-Reminder", "true")
                .build()
            chain.proceed(req)
        }
        .build()

    private val pullHttp = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.MINUTES)
        .writeTimeout(20, TimeUnit.SECONDS)
        .addInterceptor { chain ->
            val req = chain.request().newBuilder()
                .header("X-Pinggy-No-Screen", "1")
                .header("ngrok-skip-browser-warning", "1")
                .header("Bypass-Tunnel-Reminder", "true")
                .build()
            chain.proceed(req)
        }
        .build()

    private val appSystemPrompt = """
Control Android on a 0..1000 grid (0,0 top-left, 1000,1000 bottom-right).
NO thinking. Output ONE JSON action:
{"action":"tap","x":500,"y":500}
{"action":"double_tap","x":500,"y":500}
{"action":"rapid_tap","x":500,"y":500,"count":4,"ms":60}
{"action":"hold","x":500,"y":500,"ms":700}
{"action":"swipe","x":500,"y":800,"x2":500,"y2":250,"ms":200}
{"action":"type","text":"hello"}
{"action":"key","key":"back|home|recents|enter|backspace|space"}
{"action":"open","app":"settings|chrome|youtube|whatsapp|camera|gmail|files|calculator|maps"}
{"action":"wait","ms":400}
{"action":"done","note":"ok"}
Use open ONLY if the target app is not already the current APP. Otherwise tap the exact UI coordinates.
""".trimIndent()

    private val gameSystemPrompt = """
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

    private fun pickBestModel(models: List<String>, preferred: String): String? {
        if (models.isEmpty()) return null
        models.firstOrNull { it.equals(preferred, ignoreCase = true) }?.let { return it }
        models.firstOrNull { it.contains("qwen3-vl", true) && it.contains("instruct", true) }?.let { return it }
        models.firstOrNull { it.contains("qwen3-vl", true) }?.let { return it }
        models.firstOrNull {
            val l = it.lowercase()
            l.contains("-vl") || l.contains("smolvlm") || l.contains("moondream")
        }?.let { return it }
        return models.first()
    }

    /** Executes POST /api/chat with 1 automatic retry on transient HTTP 500/502/503 (common on Ollama cold load). */
    private fun postChatWithRetry(url: String, bodyStr: String): Pair<String, Long> {
        val t0 = System.currentTimeMillis()
        var lastErr = "Request failed"
        for (attempt in 0..1) {
            val req = Request.Builder()
                .url(url)
                .post(bodyStr.toRequestBody(jsonMedia))
                .build()
            try {
                http.newCall(req).execute().use { resp ->
                    val raw = resp.body?.string().orEmpty()
                    if (resp.isSuccessful) {
                        return raw to (System.currentTimeMillis() - t0)
                    }
                    lastErr = "HTTP ${resp.code}: ${raw.take(160)}"
                    if (attempt == 0 && resp.code in listOf(500, 502, 503)) {
                        Thread.sleep(600L)
                        return@use
                    }
                    throw RuntimeException(lastErr)
                }
            } catch (e: RuntimeException) {
                if (attempt == 0 && (e.message?.startsWith("HTTP 50") == true)) {
                    lastErr = e.message ?: lastErr
                    Thread.sleep(600L)
                } else {
                    throw e
                }
            }
        }
        throw RuntimeException(lastErr)
    }

    fun autoConfigure(
        rawUrl: String,
        preferredModel: String = Prefs.DEFAULT_MODEL,
        numThreads: Int = Prefs.DEFAULT_THREADS,
        autoPullIfMissing: Boolean = true,
        exactPreferred: Boolean = false,
        onProgress: (String) -> Unit = {}
    ): AutoConfigResult {
        val base = Prefs.normalizeUrl(rawUrl)
        if (base.isEmpty()) {
            return AutoConfigResult(false, "", preferredModel, 0, "Enter your server address")
        }

        val t0 = System.currentTimeMillis()
        onProgress("Checking $base…")
        val installed = mutableListOf<String>()
        val pingMs: Long
        try {
            val req = Request.Builder().url("$base/api/tags").get().build()
            http.newCall(req).execute().use { resp ->
                pingMs = System.currentTimeMillis() - t0
                if (!resp.isSuccessful) {
                    return AutoConfigResult(false, base, preferredModel, pingMs, "HTTP ${resp.code} from server")
                }
                val rawBody = resp.body?.string().orEmpty()
                if (!rawBody.trimStart().startsWith("{")) {
                    return AutoConfigResult(false, base, preferredModel, pingMs, "Non-JSON response (check URL)")
                }
                val arr = JSONObject(rawBody).optJSONArray("models") ?: JSONArray()
                for (i in 0 until arr.length()) {
                    arr.optJSONObject(i)?.optString("name")?.takeIf { it.isNotBlank() }?.let { installed.add(it) }
                }
            }
        } catch (e: Exception) {
            return AutoConfigResult(false, base, preferredModel, System.currentTimeMillis() - t0, e.message ?: "Connection failed")
        }

        var chosen = if (exactPreferred) {
            installed.firstOrNull { it.equals(preferredModel, ignoreCase = true) }
        } else {
            pickBestModel(installed, preferredModel)
        }
        var didPull = false
        if (chosen == null) {
            if (!autoPullIfMissing) {
                return AutoConfigResult(false, base, preferredModel, pingMs, if (exactPreferred) "Tap Pull & Use to download $preferredModel" else "No models installed on server")
            }
            onProgress("Downloading $preferredModel…")
            try {
                val pullBody = JSONObject().put("name", preferredModel).put("stream", false)
                val pullReq = Request.Builder()
                    .url("$base/api/pull")
                    .post(pullBody.toString().toRequestBody(jsonMedia))
                    .build()
                pullHttp.newCall(pullReq).execute().use { resp ->
                    if (!resp.isSuccessful) {
                        return AutoConfigResult(false, base, preferredModel, pingMs, "Pull failed: HTTP ${resp.code}")
                    }
                }
                chosen = preferredModel
                didPull = true
            } catch (e: Exception) {
                return AutoConfigResult(false, base, preferredModel, pingMs, "Pull error: ${e.message}")
            }
        }

        onProgress("Warming $chosen…")
        val warmOk = runCatching {
            val warmBody = JSONObject().apply {
                put("model", chosen)
                put("keep_alive", -1)
                put("options", JSONObject().apply {
                    put("num_thread", numThreads)
                    put("num_ctx", 2048)
                })
            }
            val warmReq = Request.Builder()
                .url("$base/api/generate")
                .post(warmBody.toString().toRequestBody(jsonMedia))
                .build()
            http.newCall(warmReq).execute().use { it.isSuccessful }
        }.getOrDefault(false)

        val msg = "$chosen · ${pingMs}ms" + (if (didPull) " (downloaded)" else if (!warmOk) " (cold)" else "")
        return AutoConfigResult(true, base, chosen, pingMs, msg, didPull)
    }

    /** Direct fast text-only chat call (~0.7-1.2s hot on VPS). */
    fun chat(
        vpsUrl: String,
        model: String,
        numThreads: Int,
        message: String
    ): Pair<String, Long> {
        val base = Prefs.normalizeUrl(vpsUrl)
        val payload = JSONObject().apply {
            put("model", model)
            put("stream", false)
            put("think", false)
            put("keep_alive", -1)
            put("options", JSONObject().apply {
                put("num_thread", numThreads.coerceIn(1, 32))
                put("temperature", 0.3)
                put("num_predict", 160)
                put("num_ctx", 2048)
            })
            put("messages", JSONArray().apply {
                put(JSONObject().put("role", "system").put("content", "You are SkyDroid, a fast, concise Android AI assistant. Answer briefly."))
                put(JSONObject().put("role", "user").put("content", message))
            })
        }
        val (bodyStr, dt) = postChatWithRetry("$base/api/chat", payload.toString())
        val msgObj = JSONObject(bodyStr).optJSONObject("message")
        val text = msgObj?.optString("content").orEmpty()
            .ifBlank { msgObj?.optString("thinking").orEmpty() }
            .trim()
        return (text.ifBlank { "(empty reply)" }) to dt
    }

    /**
     * Ultra-fast hybrid nextAction:
     * - When [jpegBytes] is null (App Mode with rich UI tree), runs text-only (~0.8s, 60x faster on CPU VPS!).
     * - When [jpegBytes] is provided (Game Mode or fallback), sends the AI-only annotated image.
     */
    fun nextAction(
        vpsUrl: String,
        model: String,
        numThreads: Int,
        gameMode: Boolean,
        goal: String,
        jpegBytes: ByteArray?,
        history: List<String>,
        uiHints: String = "",
        extraNote: String = "",
        activeApp: String = ""
    ): Triple<AgentAction, String, Long> {
        val base = Prefs.normalizeUrl(vpsUrl)

        val userPrompt = buildString {
            append("GOAL: ").append(goal)
            if (activeApp.isNotBlank()) {
                append("\nAPP: ").append(activeApp)
            }
            if (uiHints.isNotBlank()) {
                append("\nUI: ").append(uiHints)
            }
            if (history.isNotEmpty()) {
                append("\nRECENT: ").append(history.takeLast(if (gameMode) 3 else 4).joinToString("->"))
            }
            if (extraNote.isNotBlank()) {
                append("\nHINT: ").append(extraNote)
            }
        }

        val userMsg = JSONObject().apply {
            put("role", "user")
            put("content", userPrompt)
            if (jpegBytes != null && jpegBytes.isNotEmpty()) {
                put("images", JSONArray().put(Base64.encodeToString(jpegBytes, Base64.NO_WRAP)))
            }
        }

        val sysPrompt = when {
            gameMode -> gameSystemPrompt
            extraNote.contains("ALREADY", ignoreCase = true) -> appSystemPrompt
                .lineSequence()
                .filterNot { it.contains("\"action\":\"open\"") }
                .joinToString("\n")
            else -> appSystemPrompt
        }

        val payload = JSONObject().apply {
            put("model", model)
            put("stream", false)
            put("think", false)
            put("keep_alive", -1)
            put("format", "json")
            put("options", JSONObject().apply {
                put("num_thread", numThreads.coerceIn(1, 32))
                put("temperature", 0)
                put("num_predict", 56)
                put("num_ctx", 2048)
            })
            put("messages", JSONArray().apply {
                put(JSONObject().put("role", "system").put("content", sysPrompt))
                put(userMsg)
            })
        }

        val (bodyStr, dt) = postChatWithRetry("$base/api/chat", payload.toString())
        val msgObj = JSONObject(bodyStr).optJSONObject("message")
        val raw = msgObj?.optString("content").orEmpty()
            .ifBlank { msgObj?.optString("thinking").orEmpty() }
        if (raw.isBlank()) {
            throw RuntimeException("Empty model reply (try qwen3-vl:2b-instruct-q4_K_M)")
        }
        return Triple(parseAction(raw), raw.take(140), dt)
    }

    private fun JSONObject.numOrDefault(key: String, def: Float): Float {
        if (!has(key) || isNull(key)) return def
        return when (val v = opt(key)) {
            is Number -> v.toFloat()
            is String -> v.toFloatOrNull() ?: def
            else -> def
        }
    }

    private fun objectToAction(o: JSONObject): AgentAction {
        val rawName = o.optString("action", o.optString("cmd", "wait")).lowercase().trim()
        val boxNum = o.numOrDefault("box", o.numOrDefault("id", -1f)).toInt()
        val fromB = o.numOrDefault("from_box", o.numOrDefault("fromBox", -1f)).toInt()
        val toB = o.numOrDefault("to_box", o.numOrDefault("toBox", -1f)).toInt()
        val actName = if (rawName == "box" && boxNum > 0) "tap" else rawName
        return AgentAction(
            action = actName,
            x = o.numOrDefault("x", 500f).coerceIn(0f, 1000f),
            y = o.numOrDefault("y", 500f).coerceIn(0f, 1000f),
            x2 = o.numOrDefault("x2", 500f).coerceIn(0f, 1000f),
            y2 = o.numOrDefault("y2", 250f).coerceIn(0f, 1000f),
            text = o.optString("text", o.optString("value", o.optString("cmd", ""))),
            key = o.optString("key", ""),
            app = o.optString("app", o.optString("name", "")),
            ms = o.numOrDefault("ms", 350f).toLong().coerceIn(40L, 5000L),
            count = o.numOrDefault("count", 1f).toInt().coerceIn(1, 12),
            note = o.optString("note", ""),
            box = boxNum,
            fromBox = fromB,
            toBox = toB
        )
    }

    /** Parses either a single JSON action or a burst {"actions":[...]} array (max 6 actions). */
    fun parseActions(raw: String): List<AgentAction> {
        var cleaned = raw.replace(Regex("(?is)<think>.*?</think>"), "").trim()
        cleaned = cleaned.replace(Regex("(?i)^```(?:json)?\\s*|\\s*```$"), "").trim()
        // Extract outermost JSON object (handles nested {"actions":[{...}]}!)
        val start = cleaned.indexOf('{')
        val end = cleaned.lastIndexOf('}')
        if (start < 0 || end <= start) {
            throw RuntimeException("Non-JSON: ${raw.take(90)}")
        }
        val o = JSONObject(cleaned.substring(start, end + 1))
        val arr = o.optJSONArray("actions")
        if (arr != null && arr.length() > 0) {
            val out = mutableListOf<AgentAction>()
            for (i in 0 until minOf(arr.length(), 6)) {
                arr.optJSONObject(i)?.let { out.add(objectToAction(it)) }
            }
            if (out.isNotEmpty()) return out
        }
        return listOf(objectToAction(o))
    }

    fun parseAction(raw: String): AgentAction = parseActions(raw).first()
}
