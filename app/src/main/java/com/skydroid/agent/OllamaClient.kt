package com.skydroid.agent

import android.util.Base64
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
    val note: String = ""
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
    private val http = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(90, TimeUnit.SECONDS)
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
You control an Android phone using a virtual mouse and virtual keyboard shown ONLY in your screenshot (with a 0..1000 coordinate grid: 0,0 top-left, 1000,1000 bottom-right).
Reply with ONLY ONE compact JSON object. No thinking, no explanation.
Valid actions:
{"action":"tap","x":500,"y":500}
{"action":"double_tap","x":500,"y":500}
{"action":"rapid_tap","x":500,"y":500,"count":4,"ms":70}
{"action":"hold","x":500,"y":500,"ms":700}
{"action":"swipe","x":500,"y":800,"x2":500,"y2":250,"ms":240}
{"action":"dual","x":200,"y":760,"x2":820,"y2":760,"ms":400}
{"action":"type","text":"hello"}
{"action":"key","key":"back|home|recents|enter|backspace|space"}
{"action":"open","app":"settings|chrome|youtube|whatsapp|camera|gmail|files|calculator|maps"}
{"action":"wait","ms":500}
{"action":"done","note":"done"}
Prefer "open" to launch apps. Return "done" only when the goal is visibly complete.
""".trimIndent()

    private val gameSystemPrompt = """
You play an Android game in real time using your AI-only virtual mouse pointer and virtual keyboard shown on the 0..1000 screenshot grid.
Reply with ONLY ONE compact JSON object. No thinking, no explanation. Never return "done" while playing.
Valid actions:
{"action":"tap","x":820,"y":760}
{"action":"rapid_tap","x":820,"y":760,"count":5,"ms":60}
{"action":"hold","x":200,"y":760,"ms":650}
{"action":"swipe","x":500,"y":700,"x2":500,"y2":250,"ms":180}
{"action":"dual","x":200,"y":760,"x2":820,"y2":760,"ms":450}
{"action":"key","key":"w|a|s|d|up|down|left|right|space|fire","ms":450}
{"action":"wait","ms":200}
Keep acting toward the goal on every turn.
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

    fun autoConfigure(
        rawUrl: String,
        preferredModel: String = Prefs.DEFAULT_MODEL,
        numThreads: Int = Prefs.DEFAULT_THREADS,
        autoPullIfMissing: Boolean = true,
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

        var chosen = pickBestModel(installed, preferredModel)
        var didPull = false
        if (chosen == null) {
            if (!autoPullIfMissing) {
                return AutoConfigResult(false, base, preferredModel, pingMs, "No models installed on server")
            }
            onProgress("Downloading $preferredModel on server…")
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

        onProgress("Loading $chosen…")
        val warmOk = runCatching {
            val warmBody = JSONObject().apply {
                put("model", chosen)
                put("keep_alive", -1)
                put("options", JSONObject().apply {
                    put("num_thread", numThreads)
                    put("num_ctx", 1024)
                })
            }
            val warmReq = Request.Builder()
                .url("$base/api/generate")
                .post(warmBody.toString().toRequestBody(jsonMedia))
                .build()
            http.newCall(warmReq).execute().use { it.isSuccessful }
        }.getOrDefault(false)

        val msg = "$chosen · ${pingMs} ms" + (if (didPull) " (downloaded)" else if (!warmOk) " (cold)" else "")
        return AutoConfigResult(true, base, chosen, pingMs, msg, didPull)
    }

    fun nextAction(
        vpsUrl: String,
        model: String,
        numThreads: Int,
        gameMode: Boolean,
        goal: String,
        jpegBytes: ByteArray,
        history: List<String>,
        extraNote: String = ""
    ): Pair<AgentAction, Long> {
        val base = Prefs.normalizeUrl(vpsUrl)
        val imgB64 = Base64.encodeToString(jpegBytes, Base64.NO_WRAP)

        val userPrompt = buildString {
            append("GOAL: ").append(goal)
            if (history.isNotEmpty()) {
                append("\nRECENT: ").append(history.takeLast(if (gameMode) 3 else 4).joinToString(" -> "))
            }
            if (extraNote.isNotBlank()) {
                append("\nHINT: ").append(extraNote)
            }
        }

        // Use format:"json" instead of heavy optional-field JSON schema to avoid GBNF truncation/stalls on llama.cpp
        val payload = JSONObject().apply {
            put("model", model)
            put("stream", false)
            put("think", false)
            put("keep_alive", -1)
            put("format", "json")
            put("options", JSONObject().apply {
                put("num_thread", numThreads.coerceIn(1, 32))
                put("temperature", 0)
                put("num_predict", 64)
                put("num_ctx", 1024)
            })
            put("messages", JSONArray().apply {
                put(JSONObject().put("role", "system").put("content", if (gameMode) gameSystemPrompt else appSystemPrompt))
                put(JSONObject().apply {
                    put("role", "user")
                    put("content", userPrompt)
                    put("images", JSONArray().put(imgB64))
                })
            })
        }

        val t0 = System.currentTimeMillis()
        val req = Request.Builder()
            .url("$base/api/chat")
            .post(payload.toString().toRequestBody(jsonMedia))
            .build()

        http.newCall(req).execute().use { resp ->
            val dt = System.currentTimeMillis() - t0
            val bodyStr = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                throw RuntimeException("HTTP ${resp.code}: ${bodyStr.take(120)}")
            }
            val raw = JSONObject(bodyStr)
                .optJSONObject("message")
                ?.optString("content")
                .orEmpty()
            if (raw.isBlank()) {
                throw RuntimeException("Empty model output")
            }
            return parseAction(raw) to dt
        }
    }

    private fun JSONObject.numOrDefault(key: String, def: Float): Float {
        if (!has(key) || isNull(key)) return def
        return when (val v = opt(key)) {
            is Number -> v.toFloat()
            is String -> v.toFloatOrNull() ?: def
            else -> def
        }
    }

    private fun parseAction(raw: String): AgentAction {
        var cleaned = raw.replace(Regex("(?is)<think>.*?</think>"), "").trim()
        cleaned = cleaned.replace(Regex("(?i)^```(?:json)?\\s*|\\s*```$"), "").trim()
        val jsonStr = if (cleaned.startsWith("{")) cleaned else {
            Regex("\\{[^{}]*\\}").find(cleaned)?.value
                ?: throw RuntimeException("Non-JSON: ${raw.take(80)}")
        }
        val o = JSONObject(jsonStr)
        val actName = o.optString("action", o.optString("cmd", "wait")).lowercase().trim()
        return AgentAction(
            action = actName,
            x = o.numOrDefault("x", 500f).coerceIn(0f, 1000f),
            y = o.numOrDefault("y", 500f).coerceIn(0f, 1000f),
            x2 = o.numOrDefault("x2", 500f).coerceIn(0f, 1000f),
            y2 = o.numOrDefault("y2", 250f).coerceIn(0f, 1000f),
            text = o.optString("text", o.optString("value", "")),
            key = o.optString("key", ""),
            app = o.optString("app", o.optString("name", "")),
            ms = o.numOrDefault("ms", 350f).toLong().coerceIn(40L, 5000L),
            count = o.numOrDefault("count", 1f).toInt().coerceIn(1, 12),
            note = o.optString("note", "")
        )
    }
}
