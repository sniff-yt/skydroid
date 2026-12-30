package com.skydroid.agent

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

data class MacroStep(
    val action: String,
    val x: Float,
    val y: Float,
    val x2: Float = 0f,
    val y2: Float = 0f,
    val holdMs: Long = 80L,
    val delayAfterMs: Long = 200L
)

data class SavedMacro(
    val name: String,
    val gameId: String,
    val steps: List<MacroStep>
)

/**
 * Lightweight Demo/Learn Macro system.
 * Lets the user demonstrate taps/swipes on a stuck game (e.g., Roblox), persists them
 * to SharedPreferences JSON, replays them on demand, and formats compact summaries for the AI.
 */
object MacroRecorder {
    private const val PREFS_NAME = "skydroid_macros"
    private const val KEY_MACROS_JSON = "macros_json"
    private const val MAX_MACROS = 24
    private const val MAX_STEPS_PER_MACRO = 60
    private const val MAX_PROMPT_STEPS = 12

    private val lock = Any()
    private var recording = false
    private var currentName = ""
    private var currentGameId = ""
    private val currentSteps = mutableListOf<MacroStep>()

    fun startRecording(name: String, gameId: String) {
        val cleanName = sanitizeName(name)
        val cleanGame = gameId.trim().lowercase().take(48)
        synchronized(lock) {
            recording = true
            currentName = cleanName
            currentGameId = cleanGame
            currentSteps.clear()
        }
    }

    fun isRecording(): Boolean = synchronized(lock) { recording }

    fun activeRecordingName(): String = synchronized(lock) { currentName }

    fun activeStepCount(): Int = synchronized(lock) { currentSteps.size }

    fun recordStep(step: MacroStep) {
        val clean = sanitizeStep(step)
        synchronized(lock) {
            if (!recording) return
            if (currentSteps.size < MAX_STEPS_PER_MACRO) {
                currentSteps.add(clean)
            }
        }
    }

    fun cancelRecording() {
        synchronized(lock) {
            recording = false
            currentName = ""
            currentGameId = ""
            currentSteps.clear()
        }
    }

    fun stopAndSave(ctx: Context): SavedMacro? {
        val macro = synchronized(lock) {
            if (!recording) return null
            val out = if (currentSteps.isNotEmpty()) {
                SavedMacro(
                    name = currentName.ifBlank { "Demo" },
                    gameId = currentGameId,
                    steps = currentSteps.toList()
                )
            } else {
                null
            }
            recording = false
            currentName = ""
            currentGameId = ""
            currentSteps.clear()
            out
        } ?: return null

        val existing = listMacros(ctx).filterNot { it.name.equals(macro.name, ignoreCase = true) }.toMutableList()
        existing.add(0, macro)
        val trimmed = existing.take(MAX_MACROS)
        saveList(ctx, trimmed)
        return macro
    }

    fun listMacros(ctx: Context): List<SavedMacro> {
        val raw = prefs(ctx).getString(KEY_MACROS_JSON, "").orEmpty()
        return listFromJson(raw)
    }

    fun loadMacro(ctx: Context, name: String): SavedMacro? {
        val target = name.trim()
        if (target.isEmpty()) return null
        return listMacros(ctx).firstOrNull { it.name.equals(target, ignoreCase = true) }
    }

    fun findForGame(ctx: Context, gameId: String, pkg: String = ""): SavedMacro? {
        val macros = listMacros(ctx)
        if (macros.isEmpty()) return null
        val gid = gameId.trim().lowercase()
        val p = pkg.trim().lowercase()
        if (gid.isNotEmpty()) {
            macros.firstOrNull { it.gameId.equals(gid, ignoreCase = true) }?.let { return it }
        }
        if (p.isNotEmpty()) {
            macros.firstOrNull { m ->
                m.gameId.isNotEmpty() && (p.contains(m.gameId.lowercase()) || m.gameId.lowercase().contains(p))
            }?.let { return it }
        }
        return null
    }

    fun deleteMacro(ctx: Context, name: String): Boolean {
        val target = name.trim()
        if (target.isEmpty()) return false
        val all = listMacros(ctx)
        val remaining = all.filterNot { it.name.equals(target, ignoreCase = true) }
        if (remaining.size == all.size) return false
        saveList(ctx, remaining)
        return true
    }

    /** Formats a saved demo macro into a concise hint string so the AI can imitate the user. */
    fun formatForPrompt(macro: SavedMacro): String {
        val shown = macro.steps.take(MAX_PROMPT_STEPS).joinToString(" -> ") { s ->
            when (s.action) {
                "swipe" -> "swipe(${s.x.toInt()},${s.y.toInt()}->${s.x2.toInt()},${s.y2.toInt()},${s.holdMs}ms)"
                "hold", "long_press" -> "hold(${s.x.toInt()},${s.y.toInt()},${s.holdMs}ms)"
                else -> "tap(${s.x.toInt()},${s.y.toInt()},${s.holdMs}ms)"
            }
        }
        val extra = if (macro.steps.size > MAX_PROMPT_STEPS) " -> ...(+${macro.steps.size - MAX_PROMPT_STEPS})" else ""
        val g = if (macro.gameId.isNotBlank()) " [${macro.gameId}]" else ""
        return "DEMO MACRO \"${macro.name}\"$g (${macro.steps.size} steps): $shown$extra"
    }

    fun toJson(macro: SavedMacro): String = toJsonObject(macro).toString()

    fun fromJson(raw: String): SavedMacro? {
        if (raw.isBlank()) return null
        return runCatching {
            val obj = JSONObject(raw)
            fromJsonObject(obj)
        }.getOrNull()
    }

    fun listToJson(macros: List<SavedMacro>): String {
        val arr = JSONArray()
        for (m in macros.take(MAX_MACROS)) {
            arr.put(toJsonObject(m))
        }
        return arr.toString()
    }

    fun listFromJson(raw: String): List<SavedMacro> {
        if (raw.isBlank()) return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            val out = mutableListOf<SavedMacro>()
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                fromJsonObject(obj)?.let { out.add(it) }
            }
            out
        }.getOrDefault(emptyList())
    }

    private fun toJsonObject(macro: SavedMacro): JSONObject {
        val stepsArr = JSONArray()
        for (s in macro.steps.take(MAX_STEPS_PER_MACRO)) {
            val clean = sanitizeStep(s)
            stepsArr.put(
                JSONObject()
                    .put("action", clean.action)
                    .put("x", clean.x.toDouble())
                    .put("y", clean.y.toDouble())
                    .put("x2", clean.x2.toDouble())
                    .put("y2", clean.y2.toDouble())
                    .put("holdMs", clean.holdMs)
                    .put("delayAfterMs", clean.delayAfterMs)
            )
        }
        return JSONObject()
            .put("name", sanitizeName(macro.name))
            .put("gameId", macro.gameId.trim().lowercase().take(48))
            .put("steps", stepsArr)
    }

    private fun fromJsonObject(obj: JSONObject): SavedMacro? {
        val name = obj.optString("name", "").trim()
        if (name.isEmpty()) return null
        val gameId = obj.optString("gameId", "").trim().lowercase().take(48)
        val arr = obj.optJSONArray("steps") ?: return null
        val steps = mutableListOf<MacroStep>()
        for (i in 0 until minOf(arr.length(), MAX_STEPS_PER_MACRO)) {
            val s = arr.optJSONObject(i) ?: continue
            val act = s.optString("action", "tap").trim().lowercase().ifEmpty { "tap" }
            val x = safeFloat(s.optDouble("x", 0.0))
            val y = safeFloat(s.optDouble("y", 0.0))
            val x2 = safeFloat(s.optDouble("x2", 0.0))
            val y2 = safeFloat(s.optDouble("y2", 0.0))
            val holdMs = s.optLong("holdMs", 80L)
            val delayMs = s.optLong("delayAfterMs", 200L)
            steps.add(sanitizeStep(MacroStep(act, x, y, x2, y2, holdMs, delayMs)))
        }
        if (steps.isEmpty()) return null
        return SavedMacro(name, gameId, steps)
    }

    private fun sanitizeName(name: String): String =
        name.trim().replace(Regex("\\s+"), " ").take(40).ifBlank { "Demo" }

    private fun safeFloat(v: Double): Float = if (v.isNaN() || v.isInfinite()) 0f else v.toFloat()

    private fun sanitizeStep(s: MacroStep): MacroStep {
        val act = when (s.action.trim().lowercase()) {
            "swipe", "hold", "long_press", "tap" -> s.action.trim().lowercase()
            else -> "tap"
        }
        return MacroStep(
            action = act,
            x = (if (s.x.isNaN() || s.x.isInfinite()) 0f else s.x).coerceIn(0f, 1000f),
            y = (if (s.y.isNaN() || s.y.isInfinite()) 0f else s.y).coerceIn(0f, 1000f),
            x2 = (if (s.x2.isNaN() || s.x2.isInfinite()) 0f else s.x2).coerceIn(0f, 1000f),
            y2 = (if (s.y2.isNaN() || s.y2.isInfinite()) 0f else s.y2).coerceIn(0f, 1000f),
            holdMs = s.holdMs.coerceIn(30L, 5000L),
            delayAfterMs = s.delayAfterMs.coerceIn(0L, 10000L)
        )
    }

    private fun prefs(ctx: Context) = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private fun saveList(ctx: Context, macros: List<SavedMacro>) {
        prefs(ctx).edit().putString(KEY_MACROS_JSON, listToJson(macros)).apply()
    }
}
