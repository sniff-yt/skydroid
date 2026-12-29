package com.skydroid.agent

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.app.RemoteInput

/**
 * Handles inline replies typed directly into the real Android Live Update / notification card
 * (and Origin Island when the OS surfaces promoted notifications).
 */
class NotificationReplyReceiver : BroadcastReceiver() {
    companion object {
        const val ACTION_REPLY = "com.skydroid.agent.ACTION_REPLY"
        const val ACTION_STOP = "com.skydroid.agent.ACTION_STOP"
        const val KEY_TEXT_REPLY = "skydroid_reply_text"
    }

    override fun onReceive(context: Context, intent: Intent) {
        val svc = SkyDroidAccessibilityService.instance
        when (intent.action) {
            ACTION_STOP -> {
                svc?.stopAgent("Stopped from notification")
            }
            ACTION_REPLY -> {
                val input = RemoteInput.getResultsFromIntent(intent)
                    ?.getCharSequence(KEY_TEXT_REPLY)
                    ?.toString()
                    ?.trim()
                    .orEmpty()
                if (input.isNotEmpty()) {
                    ChatStore.add(ChatRole.USER_ISLAND, input, tag = "Notification")
                    if (svc != null) {
                        svc.startAgent(input, fromIsland = true, goHomeIfInSelf = false)
                    } else {
                        ChatStore.add(ChatRole.ERROR, "Enable Accessibility Service to run \"$input\".")
                    }
                }
            }
        }
    }
}
