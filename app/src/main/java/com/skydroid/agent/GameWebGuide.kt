package com.skydroid.agent

import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.net.URLEncoder
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * Lightweight built-in HTTPS Game & App Guide Browser for SkyDroid AI.
 * Lets the AI (or user) look up controls, walkthroughs, puzzle solutions, and tips for ANY game
 * (Roblox experiences, Poppy Playtime Ch. 5, Minecraft crafting, etc.) with strict read-only
 * HTTPS requests, caching, HTML stripping, and graceful offline fallback.
 */
object GameWebGuide {
    private val cache = ConcurrentHashMap<String, String>()
    private val http = OkHttpClient.Builder()
        .connectTimeout(4, TimeUnit.SECONDS)
        .readTimeout(5, TimeUnit.SECONDS)
        .retryOnConnectionFailure(false)
        .build()

    /** Looks up a concise 2-3 sentence guide for [rawQuery]. Thread-safe; call off main thread. */
    fun lookup(rawQuery: String): String {
        val q = rawQuery.trim().take(80)
        if (q.isEmpty()) return "Provide a game or topic to look up."
        val key = q.lowercase()
        cache[key]?.let { return it }

        // 1) Try DuckDuckGo Instant Answer API (free, keyless, fast JSON)
        val ddg = runCatching { fetchDdg(q) }.getOrNull()
        if (!ddg.isNullOrBlank()) {
            val clean = sanitize(ddg, 380)
            cache[key] = clean
            return clean
        }

        // 2) Try Wikipedia REST summary API (free, keyless, great for games & mechanics)
        val wiki = runCatching { fetchWiki(q) }.getOrNull()
        if (!wiki.isNullOrBlank()) {
            val clean = sanitize(wiki, 380)
            cache[key] = clean
            return clean
        }

        // 3) Guaranteed built-in fallback from GameKnowledge
        val local = GameKnowledge.resolve(GameKnowledge.AUTO_ID, "", q)?.controlsHint
        return if (!local.isNullOrBlank()) {
            "Offline guide: $local"
        } else {
            "No web summary found for '$q' — try a shorter title like 'Roblox Doors' or 'Minecraft'."
        }
    }

    private fun fetchDdg(query: String): String? {
        val enc = URLEncoder.encode(query, "UTF-8")
        val req = Request.Builder()
            .url("https://api.duckduckgo.com/?q=$enc&format=json&no_html=1&skip_disambig=1")
            .header("User-Agent", "SkyDroid/3.5")
            .get()
            .build()
        http.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return null
            val body = resp.body?.string().orEmpty()
            if (!body.trimStart().startsWith("{")) return null
            val obj = JSONObject(body)
            val abstractText = obj.optString("AbstractText").trim()
            if (abstractText.isNotBlank()) return abstractText
            val arr = obj.optJSONArray("RelatedTopics")
            if (arr != null && arr.length() > 0) {
                for (i in 0 until minOf(arr.length(), 3)) {
                    val t = arr.optJSONObject(i)?.optString("Text").orEmpty().trim()
                    if (t.length > 24) return t
                }
            }
            return null
        }
    }

    private fun fetchWiki(query: String): String? {
        val slug = URLEncoder.encode(query.replace(' ', '_'), "UTF-8")
        val req = Request.Builder()
            .url("https://en.wikipedia.org/api/rest_v1/page/summary/$slug")
            .header("User-Agent", "SkyDroid/3.5 (Android AI agent)")
            .get()
            .build()
        http.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return null
            val body = resp.body?.string().orEmpty()
            if (!body.trimStart().startsWith("{")) return null
            val obj = JSONObject(body)
            return obj.optString("extract").trim().takeIf { it.length > 20 }
        }
    }

    fun sanitize(raw: String, maxChars: Int = 380): String {
        val stripped = raw
            .replace(Regex("<[^>]+>"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
        return if (stripped.length > maxChars) stripped.take(maxChars - 1) + "…" else stripped
    }

    fun clearCache() {
        cache.clear()
    }
}
