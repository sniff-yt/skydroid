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
    val ms: Long = 400L,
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
        .build()

    private val pullHttp = OkHttpClient.Builder()
        .connectTimeout(6, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.MINUTES)
        .writeTimeout(20, TimeUnit.SECONDS)
        .build()

    private val systemPrompt = """
You control an Android phone with a virtual mouse and keyboard.
NO thinking. NO explanations. Output ONE raw JSON object for the SINGLE next action.
Coordinates are normalized 0..1000 (x=0 left, x=1000 right, y=0 top, y=1000 bottom).
Actions:
- {"action":"tap","x":500,"y":500}
- {"action":"double_tap","x":500,"y":500}
- {"action":"long_press","x":500,"y":500}
- {"action":"swipe","x":500,"y":800,"x2":500,"y2":250}
- {"action":"type","text":"hello"}
- {"action":"key","key":"back|home|recents|enter|backspace|space"}
- {"action":"open","app":"settings|chrome|youtube|whatsapp|camera|gmail|files|calculator|maps"}
- {"action":"wait","ms":500}
- {"action":"done","note":"short result"}
Act directly. Prefer open to launch apps. Return done immediately once goal is achieved.
""".trimIndent()

    private val actionSchema = JSONObject(
        """
        {
          "type": "object",
          "properties": {
            "action": {"type":"string","enum":["tap","double_tap","long_press","swipe","type","key","open","wait","done"]},
            "x": {"type":"number"},
            "y": {"type":"number"},
            "x2": {"type":"number"},
            "y2": {"type":"number"},
            "text": {"type":"string"},
            "key": {"type":"string"},
            "app": {"type":"string"},
            "ms": {"type":"integer"},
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

    /**
     * One-tap AI auto-configuration:
     * 1) Normalizes host/port
     * 2) Probes /api/tags & measures latency
     * 3) Auto-selects best installed vision model (or pulls qwen3-vl:2b-instruct-q4_K_M if missing)
     * 4) Pre-warms model in RAM with num_thread & num_ctx=1024
     */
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
            onProgress("Pulling $preferredModel on VPS…")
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

        // Pre-warm into RAM with optimal container CPU thread count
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
            append(if (didPull) "Pulled & ready" else "Auto-ready")
            append(" · ").append(chosen)
            append(" · ").append(pingMs).append(" ms")
            if (!warmOk) append(" (cold)")
        }
        return AutoConfigResult(true, base, chosen, pingMs, statusMsg, didPull)
    }

    fun nextAction(
        vpsUrl: String,
        model: String,
        numThreads: Int,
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
                append("\nLAST: ").append(history.takeLast(4).joinToString(" | "))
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
                put("num_predict", 40)
                put("num_ctx", 1024)
            })
            put("messages", JSONArray().apply {
                put(JSONObject().put("role", "system").put("content", systemPrompt))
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
            ms = o.optLong("ms", 400L).coerceIn(50L, 3000L),
            note = o.optString("note", "")
        )
    }
}
