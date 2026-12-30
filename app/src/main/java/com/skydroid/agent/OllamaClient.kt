package com.skydroid.agent

import android.util.Base64
import okhttp3.ConnectionPool
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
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
    val toBox: Int = -1,
    val subBox: Int = -1,
    val macro: String = ""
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
NO thinking. Never output done. NEVER single-tap the left joystick; use move (1400-2200ms) or burst actions to save turns!
Output ONLY valid JSON:
{"action":"move","dir":"up|down|left|right|up_left|up_right","ms":1600}
{"actions":[{"action":"move","dir":"up","ms":1500},{"action":"move_jump","dir":"up","ms":1200}]}
{"action":"move_jump","dir":"up","ms":1400}
{"action":"tap","x":820,"y":760}
{"action":"rapid_tap","x":820,"y":760,"count":5,"ms":55}
{"action":"hold","x":740,"y":580,"ms":1200}
{"action":"swipe","x":650,"y":450,"x2":820,"y2":450,"ms":220}
{"action":"key","key":"space|e|f|w|a|s|d","ms":1200}
{"action":"wait","ms":200}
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

    /** Executes POST /api/chat with 1 automatic retry on transient HTTP 500/502/503/504 or IO glitch (common on Ollama cold load). */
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
                    if (attempt == 0 && resp.code in listOf(500, 502, 503, 504)) {
                        Thread.sleep(600L)
                        return@use
                    }
                    throw RuntimeException(lastErr)
                }
            } catch (e: IOException) {
                lastErr = e.message ?: "Network error"
                if (attempt == 0) {
                    Thread.sleep(600L)
                } else {
                    throw RuntimeException(lastErr, e)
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
     * Ultra-fast hybrid nextActions returning parsed burst list + truncated display raw + latency.
     * - When [jpegBytes] is null (App Mode with rich UI tree), runs text-only (~0.8s, 60x faster on CPU VPS!).
     * - When [jpegBytes] is provided (Game Mode or fallback), sends the AI-only annotated image.
     */
    fun nextActions(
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
    ): Triple<List<AgentAction>, String, Long> {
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
                put("num_predict", 96)
                put("num_ctx", 2048)
            })
            put("messages", JSONArray().apply {
                put(JSONObject().put("role", "system").put("content", sysPrompt))
                put(userMsg)
            })
        }

        val (bodyStr, dt) = postChatWithRetry("$base/api/chat", payload.toString())
        if (!bodyStr.trimStart().startsWith("{")) {
            throw RuntimeException("Non-JSON server response: ${bodyStr.take(90)}")
        }
        val msgObj = JSONObject(bodyStr).optJSONObject("message")
        val raw = msgObj?.optString("content").orEmpty()
            .ifBlank { msgObj?.optString("thinking").orEmpty() }
        if (raw.isBlank()) {
            throw RuntimeException("Empty model reply (try qwen3-vl:2b-instruct-q4_K_M)")
        }
        return Triple(parseActions(raw), raw.take(140), dt)
    }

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
        val (actions, raw, dt) = nextActions(
            vpsUrl, model, numThreads, gameMode, goal, jpegBytes, history, uiHints, extraNote, activeApp
        )
        return Triple(actions.first(), raw, dt)
    }

    private fun JSONObject.strOrDefault(key: String, def: String): String {
        if (!has(key) || isNull(key)) return def
        val v = opt(key) ?: return def
        val s = v.toString()
        return if (s == "null") def else s
    }

    private fun JSONObject.numOrDefault(key: String, def: Float): Float {
        if (!has(key) || isNull(key)) return def
        val f = when (val v = opt(key)) {
            is Number -> v.toFloat()
            is String -> v.trim().toFloatOrNull() ?: def
            else -> def
        }
        return if (f.isFinite()) f else def
    }

    private fun mapToAction(m: Map<String, String>): AgentAction {
        fun num(key: String, def: Float): Float {
            val f = m[key]?.trim()?.toFloatOrNull() ?: return def
            return if (f.isFinite()) f else def
        }
        fun str(key: String, def: String = ""): String {
            val v = m[key] ?: return def
            return if (v == "null") def else v
        }
        val rawName = str("action", str("cmd", "")).lowercase().trim()
        val normName = when (rawName) {
            "walk", "run", "stick", "joystick" -> "move"
            "jump_move", "run_jump", "walk_jump" -> "move_jump"
            else -> rawName
        }
        val boxNum = num("box", num("id", -1f)).toInt()
        val rawSub = num("sub_box", num("subBox", -1f)).toInt()
        val subB = if (rawSub > 0) rawSub.coerceIn(1, 9) else -1
        val fromB = num("from_box", num("fromBox", -1f)).toInt()
        val toB = num("to_box", num("toBox", -1f)).toInt()
        val macroName = str("macro", "")
        val queryVal = str("query", "")
        val keyVal = str("key", str("dir", str("direction", "")))
        val inferred = when {
            normName.isNotEmpty() -> if (normName == "box" && boxNum > 0) "tap" else normName
            boxNum > 0 -> "tap"
            fromB > 0 && toB > 0 -> "swipe"
            macroName.isNotEmpty() -> "macro"
            queryVal.isNotEmpty() -> "browse"
            m.containsKey("dir") || m.containsKey("direction") -> "move"
            m.containsKey("x") && m.containsKey("y") -> "tap"
            else -> "wait"
        }
        val textVal = if (inferred == "browse" && queryVal.isNotEmpty()) {
            queryVal
        } else {
            str("text", str("query", str("value", str("cmd", ""))))
        }
        val defaultMs = when (inferred) {
            "move", "move_jump" -> 1400f
            "key" -> 750f
            else -> 350f
        }
        return AgentAction(
            action = inferred,
            x = num("x", 500f).coerceIn(0f, 1000f),
            y = num("y", 500f).coerceIn(0f, 1000f),
            x2 = num("x2", 500f).coerceIn(0f, 1000f),
            y2 = num("y2", 250f).coerceIn(0f, 1000f),
            text = textVal,
            key = keyVal,
            app = str("app", str("name", "")),
            ms = num("ms", defaultMs).toLong().coerceIn(40L, 5000L),
            count = num("count", 1f).toInt().coerceIn(1, 12),
            note = str("note", ""),
            box = boxNum,
            fromBox = fromB,
            toBox = toB,
            subBox = subB,
            macro = macroName
        )
    }

    private fun hasActionSignal(m: Map<String, String>): Boolean {
        val act = m["action"]?.trim().orEmpty()
        if (act.isNotEmpty() && act != "null") return true
        val cmd = m["cmd"]?.trim().orEmpty()
        if (cmd.isNotEmpty() && cmd != "null") return true
        val dirVal = m["dir"]?.trim().orEmpty().ifEmpty { m["direction"]?.trim().orEmpty() }
        if (dirVal.isNotEmpty() && dirVal != "null") return true
        val box = m["box"]?.toFloatOrNull() ?: m["id"]?.toFloatOrNull() ?: -1f
        if (box > 0f) return true
        val subB = m["sub_box"]?.toFloatOrNull() ?: m["subBox"]?.toFloatOrNull() ?: -1f
        if (subB > 0f) return true
        val fromB = m["from_box"]?.toFloatOrNull() ?: m["fromBox"]?.toFloatOrNull() ?: -1f
        val toB = m["to_box"]?.toFloatOrNull() ?: m["toBox"]?.toFloatOrNull() ?: -1f
        if (fromB > 0f && toB > 0f) return true
        val macroName = m["macro"]?.trim().orEmpty()
        if (macroName.isNotEmpty() && macroName != "null") return true
        val queryVal = m["query"]?.trim().orEmpty()
        if (queryVal.isNotEmpty() && queryVal != "null") return true
        if (m["x"]?.toFloatOrNull() != null && m["y"]?.toFloatOrNull() != null) return true
        return false
    }

    private fun objectToAction(o: JSONObject): AgentAction {
        val rawName = o.strOrDefault("action", o.strOrDefault("cmd", "wait")).lowercase().trim()
        val normName = when (rawName) {
            "walk", "run", "stick", "joystick" -> "move"
            "jump_move", "run_jump", "walk_jump" -> "move_jump"
            else -> rawName
        }
        val boxNum = o.numOrDefault("box", o.numOrDefault("id", -1f)).toInt()
        val rawSub = o.numOrDefault("sub_box", o.numOrDefault("subBox", -1f)).toInt()
        val subB = if (rawSub > 0) rawSub.coerceIn(1, 9) else -1
        val fromB = o.numOrDefault("from_box", o.numOrDefault("fromBox", -1f)).toInt()
        val toB = o.numOrDefault("to_box", o.numOrDefault("toBox", -1f)).toInt()
        val macroName = o.strOrDefault("macro", "")
        val queryVal = o.strOrDefault("query", "")
        val actName = if (normName == "box" && boxNum > 0) "tap" else normName
        val textVal = if (actName == "browse" && queryVal.isNotEmpty()) {
            queryVal
        } else {
            o.strOrDefault("text", o.strOrDefault("query", o.strOrDefault("value", o.strOrDefault("cmd", ""))))
        }
        val keyVal = o.strOrDefault("key", o.strOrDefault("dir", o.strOrDefault("direction", "")))
        val defaultMs = when (actName) {
            "move", "move_jump" -> 1400f
            "key" -> 750f
            else -> 350f
        }
        return AgentAction(
            action = actName,
            x = o.numOrDefault("x", 500f).coerceIn(0f, 1000f),
            y = o.numOrDefault("y", 500f).coerceIn(0f, 1000f),
            x2 = o.numOrDefault("x2", 500f).coerceIn(0f, 1000f),
            y2 = o.numOrDefault("y2", 250f).coerceIn(0f, 1000f),
            text = textVal,
            key = keyVal,
            app = o.strOrDefault("app", o.strOrDefault("name", "")),
            ms = o.numOrDefault("ms", defaultMs).toLong().coerceIn(40L, 5000L),
            count = o.numOrDefault("count", 1f).toInt().coerceIn(1, 12),
            note = o.strOrDefault("note", ""),
            box = boxNum,
            fromBox = fromB,
            toBox = toB,
            subBox = subB,
            macro = macroName
        )
    }

    private fun normalizeQuotes(s: String): String = s
        .replace('\u201C', '"')
        .replace('\u201D', '"')
        .replace('\u2018', '\'')
        .replace('\u2019', '\'')

    /** Removes trailing commas before '}' or ']' without mutating commas inside string literals. */
    private fun stripTrailingCommas(s: String): String {
        val out = StringBuilder(s.length)
        var inStr = false
        var quote = '"'
        var escaped = false
        var i = 0
        while (i < s.length) {
            val c = s[i]
            if (inStr) {
                out.append(c)
                if (escaped) {
                    escaped = false
                } else if (c == '\\') {
                    escaped = true
                } else if (c == quote) {
                    inStr = false
                }
            } else {
                if (c == '"' || c == '\'') {
                    inStr = true
                    quote = c
                    out.append(c)
                } else if (c == ',') {
                    var j = i + 1
                    while (j < s.length && s[j].isWhitespace()) j++
                    if (j < s.length && (s[j] == '}' || s[j] == ']')) {
                        // Drop trailing comma
                    } else {
                        out.append(c)
                    }
                } else {
                    out.append(c)
                }
            }
            i++
        }
        return out.toString()
    }

    private fun unescapeJsonStr(s: String): String {
        if (!s.contains('\\')) return s
        val out = StringBuilder(s.length)
        var i = 0
        while (i < s.length) {
            val c = s[i]
            if (c == '\\' && i + 1 < s.length) {
                when (val n = s[i + 1]) {
                    '"' -> out.append('"')
                    '\'' -> out.append('\'')
                    '\\' -> out.append('\\')
                    'n' -> out.append('\n')
                    'r' -> out.append('\r')
                    't' -> out.append('\t')
                    else -> out.append(n)
                }
                i += 2
            } else {
                out.append(c)
                i++
            }
        }
        return out.toString()
    }

    private val salvageKeys = setOf(
        "action", "cmd", "box", "id", "sub_box", "subBox", "from_box", "fromBox", "to_box", "toBox",
        "x", "y", "x2", "y2", "text", "query", "value", "key", "dir", "direction", "app", "name", "macro", "ms", "count", "note"
    )

    private val kvPairRegex = Regex(
        """["']([A-Za-z_][A-Za-z0-9_]*)["']\s*:\s*(?:"((?:\\.|[^"\\])*)"|'((?:\\.|[^'\\])*)'|(-?\d+(?:\.\d+)?))"""
    )

    private fun salvageMap(segment: String): LinkedHashMap<String, String> {
        val map = LinkedHashMap<String, String>()
        for (match in kvPairRegex.findAll(segment)) {
            val key = match.groupValues[1]
            if (key !in salvageKeys) continue
            val value = when {
                match.groups[2] != null -> unescapeJsonStr(match.groupValues[2])
                match.groups[3] != null -> unescapeJsonStr(match.groupValues[3])
                else -> match.groupValues[4]
            }
            // Keep latest complete valid value for duplicate keys (e.g. "box":1,...,"box":1)
            if (value.isNotEmpty() || !map.containsKey(key)) {
                map[key] = value
            }
        }
        return map
    }

    /** Extracts top-level balanced {...} objects inside [text] (tolerant to truncated tail). */
    private fun extractBalancedObjects(text: String): List<String> {
        val out = mutableListOf<String>()
        var depth = 0
        var start = -1
        var inStr = false
        var quote = '"'
        var escaped = false
        for (i in text.indices) {
            val c = text[i]
            if (inStr) {
                if (escaped) escaped = false
                else if (c == '\\') escaped = true
                else if (c == quote) inStr = false
                continue
            }
            if (c == '"' || c == '\'') {
                inStr = true
                quote = c
            } else if (c == '{') {
                if (depth == 0) start = i
                depth++
            } else if (c == '}') {
                if (depth > 0) {
                    depth--
                    if (depth == 0 && start >= 0) {
                        out.add(text.substring(start, i + 1))
                        start = -1
                    }
                }
            }
        }
        return out
    }

    /**
     * Parses either a single JSON action, a burst {"actions":[...]} array (max 6 actions),
     * or salvages valid fields from truncated/duplicate-key/trailing-comma/single-quoted model output.
     * Still throws RuntimeException("Non-JSON: ...") for plain prose or non-action JSON objects.
     */
    fun parseActions(raw: String): List<AgentAction> {
        var cleaned = raw.replace(Regex("(?is)<think>.*?</think>"), "").trim()
        cleaned = cleaned.replace(Regex("(?i)^```(?:json)?\\s*|\\s*```$"), "").trim()
        cleaned = normalizeQuotes(cleaned)
        val start = cleaned.indexOf('{')
        if (start < 0) {
            throw RuntimeException("Non-JSON: ${raw.take(90)}")
        }
        val slice = cleaned.substring(start)
        val sanitized = stripTrailingCommas(slice)

        // 1) Try balanced JSON objects strictly first (handles nested {"actions":[...]} and trailing prose).
        val end = sanitized.lastIndexOf('}')
        if (end > 0) {
            val candidate = sanitized.substring(0, end + 1)
            val parsedObj = runCatching { JSONObject(candidate) }.getOrNull()
            if (parsedObj != null) {
                val arr = parsedObj.optJSONArray("actions")
                if (arr != null && arr.length() > 0) {
                    val out = mutableListOf<AgentAction>()
                    for (i in 0 until minOf(arr.length(), 6)) {
                        arr.optJSONObject(i)?.let { out.add(objectToAction(it)) }
                    }
                    if (out.isNotEmpty()) return out
                }
                val keys = parsedObj.keys()
                val keyMap = LinkedHashMap<String, String>()
                while (keys.hasNext()) {
                    val k = keys.next()
                    if (k in salvageKeys && !parsedObj.isNull(k)) {
                        keyMap[k] = parsedObj.opt(k)?.toString().orEmpty()
                    }
                }
                if (hasActionSignal(keyMap)) {
                    return listOf(objectToAction(parsedObj))
                }
            }
        }

        // 2) Salvage burst array {"actions":[{...},{...} (even when truncated mid-object!).
        val actionsArrIdx = Regex("""["']actions["']\s*:\s*\[""").find(sanitized)?.range?.last?.plus(1)
        if (actionsArrIdx != null && actionsArrIdx < sanitized.length) {
            val arrTail = sanitized.substring(actionsArrIdx)
            val objs = extractBalancedObjects(arrTail)
            val burst = objs.take(6).mapNotNull { seg ->
                val m = salvageMap(seg)
                if (hasActionSignal(m)) mapToAction(m) else null
            }.toMutableList()
            // Check if there is a truncated trailing object after the last '}'
            val lastClose = arrTail.lastIndexOf('}')
            val openAfter = if (lastClose >= 0) arrTail.indexOf('{', lastClose + 1) else arrTail.indexOf('{')
            if (openAfter >= 0 && burst.size < 6) {
                val m = salvageMap(arrTail.substring(openAfter))
                if (hasActionSignal(m)) burst.add(mapToAction(m))
            }
            if (burst.isNotEmpty()) return burst
        }

        // 3) Salvage single object fields (handles missing '}', cut mid-key like "ms, duplicate keys, single quotes).
        val salvaged = salvageMap(sanitized)
        if (hasActionSignal(salvaged)) {
            return listOf(mapToAction(salvaged))
        }

        throw RuntimeException("Non-JSON: ${raw.take(90)}")
    }

    fun parseAction(raw: String): AgentAction = parseActions(raw).first()
}
