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
        .connectTimeout(6, TimeUnit.SECONDS)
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
        .connectTimeout(6, TimeUnit.SECONDS)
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
You control an Android phone with a virtual mouse and keyboard.
NO thinking. NO explanations. Output ONE raw JSON object for the SINGLE next action.
Coordinates are normalized 0..1000 (x=0 left, x=1000 right, y=0 top, y=1000 bottom).
Actions:
- {"action":"tap","x":500,"y":500}
- {"action":"double_tap","x":500,"y":500}
- {"action":"rapid_tap","x":500,"y":500,"count":5,"ms":70}
- {"action":"hold","x":500,"y":500,"ms":800}
- {"action":"swipe","x":500,"y":800,"x2":500,"y2":250,"ms":240}
- {"action":"dual","x":200,"y":760,"x2":820,"y2":760,"ms":400}
- {"action":"type","text":"hello"}
- {"action":"key","key":"back|home|recents|enter|backspace|space|w|a|s|d|up|down|left|right"}
- {"action":"open","app":"settings|chrome|youtube|whatsapp|camera|gmail|files|calculator|maps"}
- {"action":"wait","ms":300}
- {"action":"done","note":"short result"}
Act directly. Prefer open to launch apps. Return done once goal is achieved.
""".trimIndent()

    private val gameSystemPrompt = """
You play an Android game in real time using a virtual mouse and virtual keyboard.
NO thinking. Output ONE raw JSON action immediately. Never output done while playing.
Coords 0..1000 (x=0 left, x=1000 right, y=0 top, y=1000 bottom).
Actions:
- {"action":"tap","x":820,"y":760} (single attack/jump/menu click)
- {"action":"rapid_tap","x":820,"y":760,"count":5,"ms":60} (combo/fire spam)
- {"action":"hold","x":200,"y":760,"ms":700} (hold button or charge)
- {"action":"swipe","x":500,"y":700,"x2":500,"y2":250,"ms":180} (steer/dodge/jump/aim/drag)
- {"action":"dual","x":200,"y":760,"x2":820,"y2":760,"ms":450} (2 fingers: left move + right action)
- {"action":"key","key":"w|a|s|d|up|down|left|right|space|fire","ms":450} (virtual keyboard WASD joystick & space)
- {"action":"wait","ms":200}
Play aggressively toward the goal. Keep acting every frame.
""".trimIndent()

    private val actionSchema = JSONObject(
        """
        {
          "type": "object",
          "properties": {
            "action": {"type":"string","enum":["tap","double_tap","rapid_tap","long_press","hold","swipe","dual","type","key","open","wait","done"]},
            "x": {"type":"number"},
            "y": {"type":"number"},
            "x2": {"type":"number"},
            "y2": {"type":"number"},
            "text": {"type":"string"},
            "key": {"type":"string"},
            "app": {"type":"string"},
            "ms": {"type":"integer"},
            "count": {"type":"integer"},
            "note": {"type":"string"}
          },
          "required": ["action"]
        }
        """.trimIndent()
    )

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
            return AutoConfigResult(false, "", preferredModel, 0, "Enter your VPS IP or Tailscale address")
        }

        val t0 = System.currentTimeMillis()
        onProgress("Connecting to $base…")
        val installed = mutableListOf<String>()
        val pingMs: Long
        try {
            val req = Request.Builder().url("$base/api/tags").get().build()
            http.newCall(req).execute().use { resp ->
                pingMs = System.currentTimeMillis() - t0
                if (!resp.isSuccessful) {
                    return AutoConfigResult(false, base, preferredModel, pingMs, "VPS returned HTTP ${resp.code}")
                }
                val arr = JSONObject(resp.body?.string().orEmpty()).optJSONArray("models") ?: JSONArray()
                for (i in 0 until arr.length()) {
                    arr.optJSONObject(i)?.optString("name")?.takeIf { it.isNotBlank() }?.let { installed.add(it) }
                }
            }
        } catch (e: Exception) {
            return AutoConfigResult(false, base, preferredModel, System.currentTimeMillis() - t0, "Unreachable: ${e.message}")
        }

        var chosen = pickBestModel(installed, preferredModel)
        var didPull = false
        if (chosen == null) {
            if (!autoPullIfMissing) {
                return AutoConfigResult(false, base, preferredModel, pingMs, "No model found on VPS")
            }
            onProgress("Pulling $preferredModel…")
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

        onProgress("Warming $chosen (${numThreads}t)…")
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

        val statusMsg = buildString {
            append(if (didPull) "Pulled & ready" else "Ready")
            append(" · ").append(chosen)
            append(" · ").append(pingMs).append("ms")
            if (!warmOk) append(" (cold)")
        }
        return AutoConfigResult(true, base, chosen, pingMs, statusMsg, didPull)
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
                append("\nLAST: ").append(history.takeLast(if (gameMode) 3 else 4).joinToString(" | "))
            }
            if (extraNote.isNotBlank()) {
                append("\nNOTE: ").append(extraNote)
            }
        }

        val payload = JSONObject().apply {
            put("model", model)
            put("stream", false)
            put("think", false)
            put("keep_alive", -1)
            put("format", actionSchema)
            put("options", JSONObject().apply {
                put("num_thread", numThreads.coerceIn(1, 32))
                put("temperature", 0)
                put("num_predict", 44)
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
            if (!resp.isSuccessful) {
                throw RuntimeException("Ollama HTTP ${resp.code}: ${resp.body?.string()?.take(160)}")
            }
            val raw = JSONObject(resp.body?.string().orEmpty())
                .optJSONObject("message")
                ?.optString("content")
                .orEmpty()
            return parseAction(raw) to dt
        }
    }

    private fun parseAction(raw: String): AgentAction {
        var cleaned = raw.replace(Regex("(?is)<think>.*?</think>"), "").trim()
        cleaned = cleaned.replace(Regex("(?i)^```(?:json)?\\s*|\\s*```$"), "").trim()
        val jsonStr = if (cleaned.startsWith("{")) cleaned else {
            Regex("\\{[^{}]*\\}").find(cleaned)?.value ?: throw RuntimeException("Bad model JSON: ${raw.take(120)}")
        }
        val o = JSONObject(jsonStr)
        return AgentAction(
            action = o.optString("action", "wait").lowercase().trim(),
            x = o.optDouble("x", 500.0).toFloat().coerceIn(0f, 1000f),
            y = o.optDouble("y", 500.0).toFloat().coerceIn(0f, 1000f),
            x2 = o.optDouble("x2", 500.0).toFloat().coerceIn(0f, 1000f),
            y2 = o.optDouble("y2", 250.0).toFloat().coerceIn(0f, 1000f),
            text = o.optString("text", ""),
            key = o.optString("key", ""),
            app = o.optString("app", ""),
            ms = o.optLong("ms", 350L).coerceIn(40L, 5000L),
            count = o.optInt("count", 1).coerceIn(1, 12),
            note = o.optString("note", "")
        )
    }
}
