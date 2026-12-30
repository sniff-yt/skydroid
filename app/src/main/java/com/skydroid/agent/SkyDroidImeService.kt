package com.skydroid.agent

import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.inputmethodservice.InputMethodService
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.TypedValue
import android.view.Gravity
import android.view.InputDevice
import android.view.KeyCharacterMap
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.InputMethodManager
import android.widget.LinearLayout
import android.widget.TextView

/**
 * REAL Android InputMethodService (SkyDroid AI Keyboard).
 * Android OS genuinely detects this keyboard so the AI can send real KeyEvents
 * (WASD, Arrows, SPACE, ENTER, DEL, ESC, E/F/Q, digits) and text directly into
 * apps and games via InputConnection — 100% stock Android, zero root required!
 */
class SkyDroidImeService : InputMethodService() {

    companion object {
        @Volatile
        var instance: SkyDroidImeService? = null
            private set

        fun isSelected(): Boolean = instance != null
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private val activeKeyRunnables = HashMap<Int, MutableList<Runnable>>()
    private val activeKeyMeta = HashMap<Int, Pair<Long, Int>>() // keyCode -> (downTime, source)

    override fun onCreate() {
        super.onCreate()
        instance = this
    }

    fun releaseAllHeldKeys() {
        mainHandler.post {
            activeKeyRunnables.values.flatten().forEach { mainHandler.removeCallbacks(it) }
            activeKeyRunnables.clear()
            val ic = currentInputConnection
            if (ic != null) {
                val now = SystemClock.uptimeMillis()
                for ((kc, meta) in activeKeyMeta) {
                    runCatching {
                        ic.sendKeyEvent(
                            KeyEvent(meta.first, now, KeyEvent.ACTION_UP, kc, 0, 0, KeyCharacterMap.VIRTUAL_KEYBOARD, 0, 0, meta.second)
                        )
                    }
                }
            }
            activeKeyMeta.clear()
        }
    }

    override fun onDestroy() {
        activeKeyRunnables.values.flatten().forEach { mainHandler.removeCallbacks(it) }
        activeKeyRunnables.clear()
        val ic = currentInputConnection
        if (ic != null) {
            val now = SystemClock.uptimeMillis()
            for ((kc, meta) in activeKeyMeta) {
                runCatching {
                    ic.sendKeyEvent(
                        KeyEvent(meta.first, now, KeyEvent.ACTION_UP, kc, 0, 0, KeyCharacterMap.VIRTUAL_KEYBOARD, 0, 0, meta.second)
                    )
                }
            }
        }
        activeKeyMeta.clear()
        instance = null
        super.onDestroy()
    }

    override fun onEvaluateFullscreenMode(): Boolean = false

    override fun onCreateInputView(): View {
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(14), dp(8), dp(14), dp(8))
            setBackgroundColor(Color.parseColor("#131519"))
        }

        val dot = View(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(8), dp(8)).apply { marginEnd = dp(8) }
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#34C77B"))
            }
        }

        val label = TextView(this).apply {
            text = "SkyDroid AI Keyboard active"
            setTextColor(Color.parseColor("#F3F4F6"))
            textSize = 12f
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }

        val switchBtn = TextView(this).apply {
            text = "Switch keyboard"
            setTextColor(Color.WHITE)
            textSize = 11f
            setPadding(dp(12), dp(6), dp(12), dp(6))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#2D323C"))
                cornerRadius = dp(999).toFloat()
            }
            setOnClickListener {
                val imm = getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager
                imm.showInputMethodPicker()
            }
        }

        bar.addView(dot)
        bar.addView(label)
        bar.addView(switchBtn)
        return bar
    }

    fun commitTextSafe(text: String): Boolean {
        val ic = currentInputConnection ?: return false
        return try {
            ic.commitText(text, 1)
        } catch (_: Exception) {
            false
        }
    }

    /** Sends real SOURCE_KEYBOARD KeyEvent DOWN (+ hold repeats) + UP directly to the active app/game! */
    fun sendKey(keyName: String, holdMs: Long = 90L): Boolean {
        val keyCode = mapKeyCode(keyName) ?: return false
        val ic = currentInputConnection ?: return false
        val source = if (keyCode in KeyEvent.KEYCODE_DPAD_UP..KeyEvent.KEYCODE_DPAD_RIGHT) {
            InputDevice.SOURCE_DPAD or InputDevice.SOURCE_KEYBOARD
        } else {
            InputDevice.SOURCE_KEYBOARD
        }
        return try {
            activeKeyRunnables.remove(keyCode)?.forEach { mainHandler.removeCallbacks(it) }
            activeKeyMeta.remove(keyCode)?.let { old ->
                runCatching {
                    val now = SystemClock.uptimeMillis()
                    ic.sendKeyEvent(KeyEvent(old.first, now, KeyEvent.ACTION_UP, keyCode, 0, 0, KeyCharacterMap.VIRTUAL_KEYBOARD, 0, 0, old.second))
                }
            }
            val downTime = SystemClock.uptimeMillis()
            val down = KeyEvent(
                downTime, downTime, KeyEvent.ACTION_DOWN, keyCode, 0,
                0, KeyCharacterMap.VIRTUAL_KEYBOARD, 0, 0, source
            )
            val sentDown = ic.sendKeyEvent(down)
            if (!sentDown) return false
            activeKeyMeta[keyCode] = downTime to source

            val tasks = mutableListOf<Runnable>()
            val totalHold = holdMs.coerceIn(30L, 2500L)
            val repeatStep = 65L
            var elapsed = repeatStep
            var repeatCount = 1
            while (elapsed < totalHold) {
                val rCount = repeatCount
                val tick = Runnable {
                    runCatching {
                        val now = SystemClock.uptimeMillis()
                        if (currentInputConnection === ic) {
                            ic.sendKeyEvent(
                                KeyEvent(
                                    downTime, now, KeyEvent.ACTION_DOWN, keyCode, rCount,
                                    0, KeyCharacterMap.VIRTUAL_KEYBOARD, 0, 0, source
                                )
                            )
                        }
                    }
                }
                tasks.add(tick)
                mainHandler.postDelayed(tick, elapsed)
                elapsed += repeatStep
                repeatCount++
            }
            val upTask = Runnable {
                activeKeyRunnables.remove(keyCode)
                activeKeyMeta.remove(keyCode)
                runCatching {
                    val now = SystemClock.uptimeMillis()
                    ic.sendKeyEvent(
                        KeyEvent(
                            downTime, now, KeyEvent.ACTION_UP, keyCode, 0,
                            0, KeyCharacterMap.VIRTUAL_KEYBOARD, 0, 0, source
                        )
                    )
                }
            }
            tasks.add(upTask)
            activeKeyRunnables[keyCode] = tasks
            mainHandler.postDelayed(upTask, totalHold)
            true
        } catch (_: Exception) {
            false
        }
    }

    fun mapKeyCode(raw: String): Int? = when (raw.lowercase().trim()) {
        "w" -> KeyEvent.KEYCODE_W
        "a" -> KeyEvent.KEYCODE_A
        "s" -> KeyEvent.KEYCODE_S
        "d" -> KeyEvent.KEYCODE_D
        "e" -> KeyEvent.KEYCODE_E
        "f" -> KeyEvent.KEYCODE_F
        "q" -> KeyEvent.KEYCODE_Q
        "r" -> KeyEvent.KEYCODE_R
        "c" -> KeyEvent.KEYCODE_C
        "x" -> KeyEvent.KEYCODE_X
        "z" -> KeyEvent.KEYCODE_Z
        "up" -> KeyEvent.KEYCODE_DPAD_UP
        "down" -> KeyEvent.KEYCODE_DPAD_DOWN
        "left" -> KeyEvent.KEYCODE_DPAD_LEFT
        "right" -> KeyEvent.KEYCODE_DPAD_RIGHT
        "space", "jump" -> KeyEvent.KEYCODE_SPACE
        "enter", "return" -> KeyEvent.KEYCODE_ENTER
        "backspace", "del", "delete" -> KeyEvent.KEYCODE_DEL
        "esc", "escape" -> KeyEvent.KEYCODE_ESCAPE
        "shift", "sprint" -> KeyEvent.KEYCODE_SHIFT_LEFT
        "tab" -> KeyEvent.KEYCODE_TAB
        "1" -> KeyEvent.KEYCODE_1
        "2" -> KeyEvent.KEYCODE_2
        "3" -> KeyEvent.KEYCODE_3
        "4" -> KeyEvent.KEYCODE_4
        "5" -> KeyEvent.KEYCODE_5
        else -> null
    }

    private fun dp(v: Int): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), resources.displayMetrics).toInt()
}
