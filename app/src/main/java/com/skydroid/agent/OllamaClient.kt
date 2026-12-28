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

data class VpsCheckResult(
    val ok: Boolean,
    val modelReady: Boolean,
    val latencyMs: Long,
    val message: String
)

class OllamaClient {
    private val jsonMedia = "application/json; charset=utf-8".toMediaType()
    private val http = OkHttpClient.Builder()
        .connectTimeout(6, TimeUnit.SECONDS)
        .readTimeout(90, TimeUnit.SECONDS)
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

    fun checkVps(vpsUrl: String, model: String): VpsCheckResult {
        val base = vpsUrl.trim().trimEnd('/')
        val t0 = System.currentTimeMillis()
        return try {
            val req = Request.Builder().url("$base/api/tags").get().build()
            http.newCall(req).execute().use { resp ->
                val dt = System.currentTimeMillis() - t0
                if (!resp.isSuccessful) {
                    return VpsCheckResult(false, false, dt, "HTTP ${resp.code} from VPS")
                }
                val body = resp.body?.string().orEmpty()
                val arr = JSONObject(body).optJSONArray("models") ?: JSONArray()
                val baseModel = model.substringBefore(":")
                var found = false
                for (i in 0 until arr.length()) {
                    val name = arr.optJSONObject(i)?.optString("name").orEmpty()
                    if (name == model || name.startsWith(baseModel)) {
                        found = true
                        break
                    }
                }
                if (found) {
                    VpsCheckResult(true, true, dt, "Connected · $model ready (${dt} ms)")
                } else {
                    VpsCheckResult(true, false, dt, "VPS online (${dt} ms), but run: ollama pull $model")
                }
            }
        } catch (e: Exception) {
            val dt = System.currentTimeMillis() - t0
            VpsCheckResult(false, false, dt, "Cannot reach VPS: ${e.message}")
        }
    }

    fun nextAction(
        vpsUrl: String,
        model: String,
        goal: String,
        jpegBytes: ByteArray,
        history: List<String>,
        extraNote: String = ""
    ): Pair<AgentAction, Long> {
        val base = vpsUrl.trim().trimEnd('/')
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
                put("num_thread", 2)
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
                throw RuntimeException("Ollama HTTP ${resp.code}: ${resp.body?.string()?.take(180)}")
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
