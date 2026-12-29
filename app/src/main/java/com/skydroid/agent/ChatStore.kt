package com.skydroid.agent

import android.os.Handler
import android.os.Looper
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList

enum class ChatRole {
    USER_APP,
    USER_ISLAND,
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
 * Shared live message bus between the Origin/Dynamic Island overlay and MainActivity's Chat Area.
 * Any prompt typed in the Dynamic Island immediately shows up in the Chat Area along with
 * every AI response, action, raw error, and latency measurement.
 */
object ChatStore {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val messages = CopyOnWriteArrayList<ChatMessage>()
    private val listeners = CopyOnWriteArrayList<(List<ChatMessage>) -> Unit>()
    private var nextId = 1L
    private val timeFmt = SimpleDateFormat("HH:mm:ss", Locale.getDefault())

    @Synchronized
    fun add(role: ChatRole, text: String, latencyMs: Long? = null, tag: String = "") {
        val ts = timeFmt.format(Date())
        val meta = buildString {
            if (tag.isNotEmpty()) append(tag).append(" · ")
            if (latencyMs != null && latencyMs >= 0) append("${latencyMs}ms · ")
            append(ts)
        }
        messages.add(ChatMessage(nextId++, role, text, meta))
        while (messages.size > 150) {
            messages.removeAt(0)
        }
        notifyAllListeners()
    }

    fun snapshot(): List<ChatMessage> = messages.toList()

    fun clear() {
        messages.clear()
        notifyAllListeners()
    }

    fun subscribe(listener: (List<ChatMessage>) -> Unit) {
        listeners.add(listener)
        listener(snapshot())
    }

    fun unsubscribe(listener: (List<ChatMessage>) -> Unit) {
        listeners.remove(listener)
    }

    private fun notifyAllListeners() {
        val snap = snapshot()
        mainHandler.post {
            for (l in listeners) l(snap)
        }
    }
}
