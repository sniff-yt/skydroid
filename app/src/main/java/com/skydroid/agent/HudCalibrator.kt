package com.skydroid.agent

import android.content.Context

/**
 * Persistent per-game custom HUD button overrides (normalized 0..1000 coordinates).
 */
object HudCalibrator {
    private const val FILE = "skydroid_hud_cal"
    private const val SEP = "::"

    private fun sp(ctx: Context) = ctx.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    private fun norm(raw: String): String = raw.trim().lowercase().replace(SEP, "_")

    private fun keyOf(gameId: String, control: String): String =
        "${norm(gameId)}$SEP${norm(control)}"

    private fun parsePair(raw: String?): Pair<Float, Float>? {
        if (raw.isNullOrBlank()) return null
        val parts = raw.split(',')
        if (parts.size != 2) return null
        val x = parts[0].trim().toFloatOrNull() ?: return null
        val y = parts[1].trim().toFloatOrNull() ?: return null
        if (!x.isFinite() || !y.isFinite()) return null
        return x.coerceIn(0f, 1000f) to y.coerceIn(0f, 1000f)
    }

    fun setOverride(ctx: Context, gameId: String, control: String, nx: Float, ny: Float) {
        val g = norm(gameId)
        val c = norm(control)
        if (g.isEmpty() || c.isEmpty()) return
        if (!nx.isFinite() || !ny.isFinite()) return
        val x = nx.coerceIn(0f, 1000f)
        val y = ny.coerceIn(0f, 1000f)
        sp(ctx).edit().putString("$g$SEP$c", "$x,$y").apply()
    }

    fun getOverride(ctx: Context, gameId: String, control: String): Pair<Float, Float>? {
        val g = norm(gameId)
        val c = norm(control)
        if (g.isEmpty() || c.isEmpty()) return null
        return parsePair(sp(ctx).getString(keyOf(g, c), null))
    }

    fun clearGame(ctx: Context, gameId: String) {
        val g = norm(gameId)
        if (g.isEmpty()) return
        val prefix = "$g$SEP"
        val prefs = sp(ctx)
        val editor = prefs.edit()
        var removed = false
        for (k in prefs.all.keys) {
            if (k.startsWith(prefix)) {
                editor.remove(k)
                removed = true
            }
        }
        if (removed) editor.apply()
    }

    fun listOverrides(ctx: Context, gameId: String): Map<String, Pair<Float, Float>> {
        val g = norm(gameId)
        if (g.isEmpty()) return emptyMap()
        val prefix = "$g$SEP"
        val out = LinkedHashMap<String, Pair<Float, Float>>()
        for ((k, v) in sp(ctx).all) {
            if (k.startsWith(prefix)) {
                val pair = parsePair(v as? String) ?: continue
                out[k.removePrefix(prefix)] = pair
            }
        }
        return out
    }
}
