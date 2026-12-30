package com.skydroid.agent

import android.content.Context
import android.os.Handler
import android.os.Looper
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors

enum class ChatRole {
    USER_APP,
    USER_BUDDY,
    AI,
    ACTION,
    ERROR,
    SYSTEM
}

data class ChatMessage(
    val id: Long,
    val role: ChatRole,
    val text: String,
    val meta: String = ""
)

/**
 * Shared live message bus between the M3 Expressive Buddy drawer and MainActivity's Chat Area.
 * Any prompt typed in the Buddy drawer immediately shows up in the Chat Area along with
 * every AI response, action, raw error, and latency measurement.
 * Persists up to 100 recent messages in SharedPreferences when [init] has been called.
 */
object ChatStore {
    private const val PREFS_FILE = "skydroid_chat_history"
    private const val KEY_MESSAGES = "messages"
    private const val MAX_MEMORY = 150
    private const val MAX_PERSIST = 100

    private val mainHandler: Handler? = runCatching { Handler(Looper.getMainLooper()) }.getOrNull()
    private val persistExec = Executors.newSingleThreadExecutor { r ->
        Thread(r, "SkyDroid-ChatPersist").apply { isDaemon = true }
    }
    private val messages = CopyOnWriteArrayList<ChatMessage>()
    private val listeners = CopyOnWriteArrayList<(List<ChatMessage>) -> Unit>()
    private var nextId = 1L
    private val timeFmt = SimpleDateFormat("HH:mm:ss", Locale.getDefault())

    @Volatile
    private var appCtx: Context? = null

    @Volatile
    private var initialized = false

    @Synchronized
    fun init(ctx: Context) {
        val safeCtx = runCatching { ctx.applicationContext ?: ctx }.getOrNull() ?: return
        appCtx = safeCtx
        if (initialized) return
        initialized = true

        val loaded = runCatching {
            val raw = safeCtx.getSharedPreferences(PREFS_FILE, Context.MODE_PRIVATE)
                .getString(KEY_MESSAGES, null)
                .orEmpty()
            if (raw.isBlank()) return@runCatching emptyList<ChatMessage>()
            val arr = JSONArray(raw)
            val out = ArrayList<ChatMessage>(minOf(arr.length(), MAX_PERSIST))
            val startIdx = (arr.length() - MAX_PERSIST).coerceAtLeast(0)
            for (i in startIdx until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val roleName = obj.optString("role", ChatRole.SYSTEM.name)
                val role = if (roleName == "USER_ISLAND") {
                    ChatRole.USER_BUDDY
                } else {
                    runCatching { ChatRole.valueOf(roleName) }.getOrDefault(ChatRole.SYSTEM)
                }
                val text = obj.optString("text", "")
                val meta = obj.optString("meta", "")
                val id = obj.optLong("id", (i + 1).toLong())
                out.add(ChatMessage(id, role, text, meta))
            }
            out
        }.getOrDefault(emptyList())

        if (loaded.isNotEmpty()) {
            val maxLoadedId = loaded.maxOf { it.id }
            val existing = messages.toList()
            messages.clear()
            messages.addAll(loaded)
            var curId = maxOf(nextId, maxLoadedId + 1L)
            for (m in existing) {
                messages.add(if (m.id <= maxLoadedId) m.copy(id = curId++) else m)
                curId = maxOf(curId, m.id + 1L)
            }
            nextId = curId
            while (messages.size > MAX_MEMORY) {
                messages.removeAt(0)
            }
            notifyAllListeners()
        }
    }

    @Synchronized
    fun add(role: ChatRole, text: String, latencyMs: Long? = null, tag: String = "") {
        val ts = timeFmt.format(Date())
        val meta = buildString {
            if (tag.isNotEmpty()) append(tag).append(" · ")
            if (latencyMs != null && latencyMs >= 0) append("${latencyMs}ms · ")
            append(ts)
        }
        messages.add(ChatMessage(nextId++, role, text, meta))
        while (messages.size > MAX_MEMORY) {
            messages.removeAt(0)
        }
        persistAsync(messages.takeLast(MAX_PERSIST))
        notifyAllListeners()
    }

    fun snapshot(): List<ChatMessage> = messages.toList()

    @Synchronized
    fun clear() {
        messages.clear()
        persistAsync(emptyList())
        notifyAllListeners()
    }

    fun subscribe(listener: (List<ChatMessage>) -> Unit) {
        listeners.add(listener)
        listener(snapshot())
    }

    fun unsubscribe(listener: (List<ChatMessage>) -> Unit) {
        listeners.remove(listener)
    }

    private fun persistAsync(items: List<ChatMessage>) {
        val ctx = appCtx ?: return
        runCatching {
            persistExec.execute {
                runCatching {
                    val sp = ctx.getSharedPreferences(PREFS_FILE, Context.MODE_PRIVATE)
                    if (items.isEmpty()) {
                        sp.edit().remove(KEY_MESSAGES).apply()
                    } else {
                        val arr = JSONArray()
                        for (m in items.takeLast(MAX_PERSIST)) {
                            arr.put(
                                JSONObject()
                                    .put("id", m.id)
                                    .put("role", m.role.name)
                                    .put("text", m.text)
                                    .put("meta", m.meta)
                            )
                        }
                        sp.edit().putString(KEY_MESSAGES, arr.toString()).apply()
                    }
                }
            }
        }
    }

    private fun notifyAllListeners() {
        val snap = snapshot()
        val handler = mainHandler
        if (handler != null) {
            handler.post {
                for (l in listeners) l(snap)
            }
        } else {
            for (l in listeners) l(snap)
        }
    }
}
