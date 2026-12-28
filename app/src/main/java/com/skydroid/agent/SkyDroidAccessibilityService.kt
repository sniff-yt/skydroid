package com.skydroid.agent

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.util.DisplayMetrics
import android.util.TypedValue
import android.view.Display
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import kotlin.coroutines.resume

class SkyDroidAccessibilityService : AccessibilityService() {

    companion object {
        @Volatile
        var instance: SkyDroidAccessibilityService? = null
            private set

        fun isEnabled(): Boolean = instance != null
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val ollama = OllamaClient()
    private val annotator = AiFrameAnnotator()

    private lateinit var wm: WindowManager
    private var barView: LinearLayout? = null
    private var barParams: WindowManager.LayoutParams? = null
    private var statusTv: TextView? = null
    private var modeBtn: TextView? = null
    private var goalEt: EditText? = null
    private var actionBtn: Button? = null

    private var agentJob: Job? = null
    private var screenW = 1080
    private var screenH = 2400
    private var activeGameMode = false
    private var lastScreenshotAt = 0L

    private val appPackages = mapOf(
        "settings" to "com.android.settings",
        "chrome" to "com.android.chrome",
        "browser" to "com.android.chrome",
        "youtube" to "com.google.android.youtube",
        "gmail" to "com.google.android.gm",
        "maps" to "com.google.android.apps.maps",
        "play store" to "com.android.vending",
        "playstore" to "com.android.vending",
        "camera" to "com.android.camera2",
        "photos" to "com.google.android.apps.photos",
        "gallery" to "com.google.android.apps.photos",
        "files" to "com.google.android.documentsui",
        "calculator" to "com.google.android.calculator",
        "clock" to "com.google.android.deskclock",
        "calendar" to "com.google.android.calendar",
        "messages" to "com.google.android.apps.messaging",
        "phone" to "com.android.dialer",
        "whatsapp" to "com.whatsapp",
        "telegram" to "org.telegram.messenger",
        "instagram" to "com.instagram.android",
        "spotify" to "com.spotify.music",
        "notes" to "com.google.android.keep"
    )

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        activeGameMode = Prefs.isGameMode(this)
        refreshScreenSize()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit

    override fun onInterrupt() {
        stopAgent("Interrupted")
    }

    override fun onDestroy() {
        stopAgent("Stopped")
        hideOverlay()
        scope.cancel()
        instance = null
        super.onDestroy()
    }

    private fun refreshScreenSize() {
        val bounds = wm.currentWindowMetrics.bounds
        screenW = bounds.width().coerceAtLeast(1)
        screenH = bounds.height().coerceAtLeast(1)
    }

    private fun dp(v: Int): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), resources.displayMetrics).toInt()

    fun isOverlayShowing(): Boolean = barView != null

    fun syncModeFromPrefs() {
        activeGameMode = Prefs.isGameMode(this)
        updateModeChip()
    }

    /**
     * Keeps the floating bar non-focusable while idle/running so underlying apps & games
     * receive all input focus, keyboard typing, and Back key events cleanly.
     */
    private fun setBarFocusable(focusable: Boolean) {
        val bar = barView ?: return
        val params = barParams ?: return
        val nextFlags = if (focusable) {
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
        } else {
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
        }
        if (params.flags != nextFlags) {
            params.flags = nextFlags
            runCatching { wm.updateViewLayout(bar, params) }
        }
        if (!focusable) {
            goalEt?.let { et ->
                et.clearFocus()
                val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
                imm.hideSoftInputFromWindow(et.windowToken, 0)
            }
        }
    }

    private fun updateModeChip() {
        modeBtn?.apply {
            text = if (activeGameMode) "Game" else "App"
            setTextColor(Color.parseColor(if (activeGameMode) "#E8DEF8" else "#D3E3FD"))
            background = GradientDrawable().apply {
                setColor(Color.parseColor(if (activeGameMode) "#4A4458" else "#0842A0"))
                cornerRadius = dp(8).toFloat()
            }
        }
    }

    /** Clean, minimal control pill only. Virtual cursor & keyboard are AI-only on captured frames. */
    fun showOverlay() {
        activeGameMode = Prefs.isGameMode(this)
        if (barView != null) {
            updateModeChip()
            return
        }
        refreshScreenSize()

        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(8), dp(12), dp(10))
            background = GradientDrawable().apply {
                setColor(Color.argb(242, 26, 29, 36))
                cornerRadius = dp(20).toFloat()
                setStroke(dp(1), Color.parseColor("#303540"))
            }
        }

        val topRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val handle = TextView(this).apply {
            text = "SkyDroid"
            setTextColor(Color.parseColor("#E3E6EE"))
            textSize = 12f
            setPadding(dp(2), dp(2), dp(8), dp(2))
        }

        val chip = TextView(this).apply {
            textSize = 11f
            setPadding(dp(8), dp(2), dp(8), dp(2))
            setOnClickListener {
                activeGameMode = !activeGameMode
                Prefs.setGameMode(this@SkyDroidAccessibilityService, activeGameMode)
                updateModeChip()
                statusTv?.text = if (activeGameMode) "Game mode" else "App mode"
            }
        }
        modeBtn = chip

        val status = TextView(this).apply {
            text = "Idle"
            setTextColor(Color.parseColor("#9AA0AE"))
            textSize = 11f
            gravity = Gravity.END
            isSingleLine = true
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = dp(8)
                marginEnd = dp(8)
            }
        }
        statusTv = status

        val closeBtn = TextView(this).apply {
            text = "Close"
            setTextColor(Color.parseColor("#9AA0AE"))
            textSize = 11f
            setPadding(dp(6), dp(2), dp(2), dp(2))
            setOnClickListener {
                stopAgent("Closed")
                hideOverlay()
            }
        }

        topRow.addView(handle)
        topRow.addView(chip)
        topRow.addView(status)
        topRow.addView(closeBtn)

        val inputRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(8), 0, 0)
        }

        val et = EditText(this).apply {
            hint = "Command"
            setHintTextColor(Color.parseColor("#6E7482"))
            setTextColor(Color.parseColor("#E3E6EE"))
            textSize = 13f
            isSingleLine = true
            imeOptions = EditorInfo.IME_ACTION_GO
            setPadding(dp(12), dp(7), dp(12), dp(7))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#232730"))
                cornerRadius = dp(12).toFloat()
            }
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = dp(8)
            }
            setOnTouchListener { v, ev ->
                if (ev.action == MotionEvent.ACTION_DOWN) {
                    setBarFocusable(true)
                    v.requestFocus()
                    v.postDelayed({
                        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
                        imm.showSoftInput(v, InputMethodManager.SHOW_IMPLICIT)
                    }, 80)
                }
                false
            }
            setOnEditorActionListener { _, actionId, _ ->
                if (actionId == EditorInfo.IME_ACTION_GO || actionId == EditorInfo.IME_ACTION_DONE) {
                    triggerRunFromBar()
                    true
                } else false
            }
        }
        goalEt = et

        val btn = Button(this).apply {
            text = "Run"
            isAllCaps = false
            textSize = 13f
            setTextColor(Color.parseColor("#062E6F"))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#A8C7FA"))
                cornerRadius = dp(12).toFloat()
            }
            minWidth = dp(58)
            minimumHeight = dp(34)
            setPadding(dp(12), dp(4), dp(12), dp(4))
            setOnClickListener {
                if (agentJob?.isActive == true) {
                    stopAgent("Stopped")
                } else {
                    triggerRunFromBar()
                }
            }
        }
        actionBtn = btn
        updateModeChip()

        inputRow.addView(et)
        inputRow.addView(btn)
        container.addView(topRow)
        container.addView(inputRow)

        val dm: DisplayMetrics = resources.displayMetrics
        val params = WindowManager.LayoutParams(
            (dm.widthPixels * 0.92f).toInt(),
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            // Start non-focusable so underlying apps & games never lose keyboard/back focus!
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = dp(40)
        }

        // Drag handle
        var downY = 0f
        var startY = 0
        handle.setOnTouchListener { _, ev ->
            when (ev.action) {
                MotionEvent.ACTION_DOWN -> {
                    setBarFocusable(false)
                    downY = ev.rawY
                    startY = params.y
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    params.y = (startY + (ev.rawY - downY).toInt()).coerceAtLeast(dp(8))
                    runCatching { wm.updateViewLayout(container, params) }
                    true
                }
                else -> false
            }
        }

        wm.addView(container, params)
        barView = container
        barParams = params
    }

    private fun triggerRunFromBar() {
        setBarFocusable(false)
        val raw = goalEt?.text?.toString()?.trim().orEmpty()
        val goal = raw.ifEmpty { if (activeGameMode) "Play the game and keep progressing" else "" }
        if (goal.isEmpty()) {
            statusTv?.text = "Enter a command"
            return
        }
        startAgent(goal)
    }

    fun hideOverlay() {
        barView?.let { runCatching { wm.removeView(it) } }
        barView = null
        barParams = null
        statusTv = null
        modeBtn = null
        goalEt = null
        actionBtn = null
    }

    private fun setStatus(msg: String, running: Boolean? = null) {
        scope.launch {
            statusTv?.text = msg
            if (running != null) {
                actionBtn?.text = if (running) "Stop" else "Run"
                (actionBtn?.background as? GradientDrawable)?.setColor(
                    Color.parseColor(if (running) "#F2B8B5" else "#A8C7FA")
                )
                actionBtn?.setTextColor(Color.parseColor(if (running) "#601410" else "#062E6F"))
            }
        }
    }

    fun stopAgent(reason: String = "Stopped") {
        agentJob?.cancel()
        agentJob = null
        annotator.reset()
        setStatus(reason, running = false)
    }

    fun startAgent(goal: String) {
        showOverlay()
        setBarFocusable(false)
        agentJob?.cancel()
        annotator.reset()

        val vpsUrl = Prefs.getVpsUrl(this)
        if (vpsUrl.isEmpty()) {
            setStatus("Set server URL first", running = false)
            return
        }
        val model = Prefs.getModel(this)
        val threads = Prefs.getThreads(this)
        val speed = Prefs.getSpeed(this)
        val maxSteps = Prefs.getMaxSteps(this) // 0 = Unlimited
        val isGame = activeGameMode
        val settleMs = Prefs.settleDelayMs(speed, isGame)
        val capW = if (isGame) 384 else 448
        val capQ = if (isGame) 48 else 55

        setStatus("Starting", running = true)
        agentJob = scope.launch {
            val history = mutableListOf<String>()
            var lastSig = ""
            var repeats = 0
            var step = 0
            var capFailures = 0

            try {
                while (isActive && (maxSteps == 0 || step < maxSteps)) {
                    step++
                    refreshScreenSize()

                    val (jpg, errMsg) = captureAnnotatedAiJpeg(capW, capQ, isGame)
                    if (jpg == null) {
                        capFailures++
                        setStatus(errMsg)
                        if (capFailures >= 8) {
                            setStatus("Capture failed: $errMsg", running = false)
                            return@launch
                        }
                        delay(450)
                        continue
                    }
                    capFailures = 0

                    val note = if (!isGame && repeats >= 2) {
                        "Last action repeated. Try a different coordinate, swipe, or done."
                    } else ""
                    setStatus(if (maxSteps == 0) "Step $step · thinking" else "$step/$maxSteps · working")

                    val (act, llmMs) = withContext(Dispatchers.IO) {
                        ollama.nextAction(vpsUrl, model, threads, isGame, goal, jpg, history, note)
                    }
                    if (!isActive) break

                    val sig = "${act.action}:${act.x.toInt()}:${act.y.toInt()}:${act.text}:${act.key}:${act.app}"
                    if (sig == lastSig) repeats++ else { lastSig = sig; repeats = 0 }

                    val summary = executeAction(act)
                    history.add(summary)
                    setStatus("#$step $summary (${llmMs}ms)")

                    if (!isGame && act.action == "done") {
                        setStatus("Done (${llmMs}ms)", running = false)
                        return@launch
                    }
                    if (!isGame && repeats >= 4) {
                        setStatus("Stopped: stuck", running = false)
                        return@launch
                    }
                    delay(settleMs)
                }
                setStatus("Done ($step steps)", running = false)
            } catch (_: kotlinx.coroutines.CancellationException) {
                // Normal cancel
            } catch (e: Exception) {
                setStatus("Err: ${e.message?.take(42) ?: "unknown"}", running = false)
            }
        }
    }

    /**
     * Android 11+ rate-limits AccessibilityService.takeScreenshot() to ~1/sec
     * (ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT = 3). Respecting that cooldown avoids
     * infinite failed capture retries.
     */
    private suspend fun captureAnnotatedAiJpeg(
        maxWidth: Int,
        quality: Int,
        gameMode: Boolean
    ): Pair<ByteArray?, String> {
        val elapsed = System.currentTimeMillis() - lastScreenshotAt
        if (elapsed < 1050L) {
            delay(1050L - elapsed)
        }
        // Keep the floating control bar hidden only during the actual capture frame so AI sees clean app UI
        barView?.visibility = View.INVISIBLE
        delay(35L)
        val result = suspendCancellableCoroutine<Pair<ByteArray?, String>> { cont ->
            takeScreenshot(
                Display.DEFAULT_DISPLAY,
                mainExecutor,
                object : TakeScreenshotCallback {
                    override fun onSuccess(screenshot: ScreenshotResult) {
                        lastScreenshotAt = System.currentTimeMillis()
                        try {
                            val hw = screenshot.hardwareBuffer
                            val soft = Bitmap.wrapHardwareBuffer(hw, screenshot.colorSpace)
                                ?.copy(Bitmap.Config.ARGB_8888, false)
                            hw.close()
                            if (soft == null) {
                                cont.resume(null to "Blank frame")
                                return
                            }
                            val scaled = if (soft.width > maxWidth) {
                                val h = (soft.height * (maxWidth.toFloat() / soft.width)).toInt().coerceAtLeast(1)
                                Bitmap.createScaledBitmap(soft, maxWidth, h, true).also {
                                    if (it !== soft) soft.recycle()
                                }
                            } else soft

                            // Draw virtual mouse cursor, swipe vector, grid & keyboard state ONLY for AI
                            val annotated = annotator.annotateForAi(scaled, gameMode)
                            scaled.recycle()

                            val out = ByteArrayOutputStream()
                            annotated.compress(Bitmap.CompressFormat.JPEG, quality, out)
                            annotated.recycle()
                            cont.resume(out.toByteArray() to "")
                        } catch (e: Exception) {
                            cont.resume(null to (e.message ?: "Encode error"))
                        }
                    }

                    override fun onFailure(errorCode: Int) {
                        val reason = when (errorCode) {
                            ERROR_TAKE_SCREENSHOT_INTERNAL_ERROR -> "Internal error"
                            ERROR_TAKE_SCREENSHOT_NO_ACCESSIBILITY_ACCESS -> "No access"
                            ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT -> "Rate limit"
                            ERROR_TAKE_SCREENSHOT_INVALID_DISPLAY -> "Bad display"
                            else -> "Cap err $errorCode"
                        }
                        if (errorCode == ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT) {
                            lastScreenshotAt = System.currentTimeMillis()
                        }
                        cont.resume(null to reason)
                    }
                }
            )
        }
        barView?.visibility = View.VISIBLE
        return result
    }

    private suspend fun executeAction(act: AgentAction): String = when (act.action) {
        "tap" -> {
            annotator.recordTap(act.x, act.y)
            val px = act.x / 1000f * screenW
            val py = act.y / 1000f * screenH
            val ok = dispatchTap(px, py, 45L)
            if (ok) "tap(${act.x.toInt()},${act.y.toInt()})" else "tap_fail"
        }
        "double_tap" -> {
            annotator.recordTap(act.x, act.y)
            val px = act.x / 1000f * screenW
            val py = act.y / 1000f * screenH
            dispatchTap(px, py, 40L)
            delay(75)
            dispatchTap(px, py, 40L)
            "2x(${act.x.toInt()},${act.y.toInt()})"
        }
        "rapid_tap" -> {
            annotator.recordTap(act.x, act.y)
            val px = act.x / 1000f * screenW
            val py = act.y / 1000f * screenH
            val n = act.count.coerceIn(2, 12)
            val gap = act.ms.coerceIn(45L, 260L)
            repeat(n) {
                dispatchTap(px, py, 32L)
                delay(gap)
            }
            "rapid x$n"
        }
        "long_press", "hold" -> {
            annotator.recordTap(act.x, act.y)
            val px = act.x / 1000f * screenW
            val py = act.y / 1000f * screenH
            val dur = if (act.action == "hold") act.ms.coerceIn(150L, 4000L) else 650L
            dispatchTap(px, py, dur)
            "hold ${dur}ms"
        }
        "swipe" -> {
            annotator.recordSwipe(act.x, act.y, act.x2, act.y2)
            val ok = dispatchSwipe(
                act.x / 1000f * screenW,
                act.y / 1000f * screenH,
                act.x2 / 1000f * screenW,
                act.y2 / 1000f * screenH,
                act.ms.coerceIn(80L, 1200L)
            )
            if (ok) "swipe" else "swipe_fail"
        }
        "dual" -> {
            annotator.recordTap(act.x2, act.y2)
            val ok = dispatchDualTouch(
                act.x / 1000f * screenW,
                act.y / 1000f * screenH,
                act.x2 / 1000f * screenW,
                act.y2 / 1000f * screenH,
                act.ms.coerceIn(120L, 2500L)
            )
            if (ok) "dual" else "dual_fail"
        }
        "type" -> {
            annotator.recordKey(act.text.take(10))
            if (typeTextIntoFocused(act.text)) "type(${act.text.take(12)})" else "no_input"
        }
        "key" -> {
            val k = act.key.lowercase().trim()
            annotator.recordKey(k)
            pressVirtualKey(k, act.ms.coerceIn(120L, 1500L))
            "key($k)"
        }
        "open" -> {
            val launched = launchAppByName(act.app)
            delay(650)
            if (launched) "open(${act.app})" else "no_app(${act.app})"
        }
        "wait" -> {
            delay(act.ms)
            "wait ${act.ms}ms"
        }
        "done" -> "done"
        else -> "noop"
    }

    private suspend fun dispatchTap(x: Float, y: Float, durationMs: Long): Boolean =
        suspendCancellableCoroutine { cont ->
            val p = Path().apply { moveTo(x, y) }
            val stroke = GestureDescription.StrokeDescription(p, 0L, durationMs)
            val sent = dispatchGesture(GestureDescription.Builder().addStroke(stroke).build(), object : GestureResultCallback() {
                override fun onCompleted(g: GestureDescription?) { if (cont.isActive) cont.resume(true) }
                override fun onCancelled(g: GestureDescription?) { if (cont.isActive) cont.resume(false) }
            }, null)
            if (!sent && cont.isActive) cont.resume(false)
        }

    private suspend fun dispatchSwipe(x1: Float, y1: Float, x2: Float, y2: Float, durationMs: Long): Boolean =
        suspendCancellableCoroutine { cont ->
            val p = Path().apply { moveTo(x1, y1); lineTo(x2, y2) }
            val stroke = GestureDescription.StrokeDescription(p, 0L, durationMs)
            val sent = dispatchGesture(GestureDescription.Builder().addStroke(stroke).build(), object : GestureResultCallback() {
                override fun onCompleted(g: GestureDescription?) { if (cont.isActive) cont.resume(true) }
                override fun onCancelled(g: GestureDescription?) { if (cont.isActive) cont.resume(false) }
            }, null)
            if (!sent && cont.isActive) cont.resume(false)
        }

    private suspend fun dispatchDualTouch(
        x1: Float, y1: Float, x2: Float, y2: Float, durationMs: Long
    ): Boolean = suspendCancellableCoroutine { cont ->
        val p1 = Path().apply { moveTo(x1, y1) }
        val p2 = Path().apply { moveTo(x2, y2) }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(p1, 0L, durationMs))
            .addStroke(GestureDescription.StrokeDescription(p2, 0L, durationMs))
            .build()
        val sent = dispatchGesture(gesture, object : GestureResultCallback() {
            override fun onCompleted(g: GestureDescription?) { if (cont.isActive) cont.resume(true) }
            override fun onCancelled(g: GestureDescription?) { if (cont.isActive) cont.resume(false) }
        }, null)
        if (!sent && cont.isActive) cont.resume(false)
    }

    private fun findEditableNode(): AccessibilityNodeInfo? {
        val root = rootInActiveWindow ?: return null
        val focused = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
        if (focused != null && focused.isEditable) return focused
        val q = ArrayDeque<AccessibilityNodeInfo>()
        q.add(root)
        while (q.isNotEmpty()) {
            val node = q.removeFirst()
            if (node.isEditable && node.isVisibleToUser) return node
            for (i in 0 until node.childCount) node.getChild(i)?.let { q.add(it) }
        }
        return null
    }

    private fun typeTextIntoFocused(text: String): Boolean {
        val node = findEditableNode() ?: return false
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        }
        if (node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) return true
        val cb = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cb.setPrimaryClip(ClipData.newPlainText("SkyDroid", text))
        return node.performAction(AccessibilityNodeInfo.ACTION_PASTE)
    }

    private suspend fun pressVirtualKey(key: String, holdMs: Long) {
        if (activeGameMode) {
            val cx = 0.20f * screenW
            val cy = 0.76f * screenH
            val r = 0.13f * screenW.coerceAtMost(screenH)
            when (key) {
                "w", "up" -> { annotator.recordSwipe(200f, 760f, 200f, 630f); dispatchSwipe(cx, cy, cx, cy - r, holdMs); return }
                "s", "down" -> { annotator.recordSwipe(200f, 760f, 200f, 890f); dispatchSwipe(cx, cy, cx, cy + r, holdMs); return }
                "a", "left" -> { annotator.recordSwipe(200f, 760f, 110f, 760f); dispatchSwipe(cx, cy, cx - r, cy, holdMs); return }
                "d", "right" -> { annotator.recordSwipe(200f, 760f, 290f, 760f); dispatchSwipe(cx, cy, cx + r, cy, holdMs); return }
                "space", "jump" -> { annotator.recordTap(840f, 780f); dispatchTap(0.84f * screenW, 0.78f * screenH, 50L); return }
                "fire", "attack", "e", "f" -> { annotator.recordTap(780f, 660f); dispatchTap(0.78f * screenW, 0.66f * screenH, holdMs.coerceAtMost(500L)); return }
            }
        }
        when (key) {
            "back", "escape", "esc" -> performGlobalAction(GLOBAL_ACTION_BACK)
            "home" -> performGlobalAction(GLOBAL_ACTION_HOME)
            "recents", "overview" -> performGlobalAction(GLOBAL_ACTION_RECENTS)
            "notifications" -> performGlobalAction(GLOBAL_ACTION_NOTIFICATIONS)
            "enter", "return" -> findEditableNode()?.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
            "backspace" -> {
                val node = findEditableNode() ?: return
                val cur = node.text?.toString().orEmpty()
                if (cur.isNotEmpty()) {
                    node.performAction(
                        AccessibilityNodeInfo.ACTION_SET_TEXT,
                        Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, cur.dropLast(1)) }
                    )
                }
            }
            "space" -> {
                val node = findEditableNode() ?: return
                val cur = node.text?.toString().orEmpty()
                node.performAction(
                    AccessibilityNodeInfo.ACTION_SET_TEXT,
                    Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, "$cur ") }
                )
            }
        }
    }

    private fun launchAppByName(name: String): Boolean {
        val key = name.lowercase().trim()
        val pkg = appPackages[key] ?: run {
            val pm = packageManager
            val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
            pm.queryIntentActivities(intent, 0).firstOrNull {
                it.loadLabel(pm).toString().lowercase().contains(key) ||
                    it.activityInfo.packageName.lowercase().contains(key)
            }?.activityInfo?.packageName
        } ?: return false
        val launch = packageManager.getLaunchIntentForPackage(pkg) ?: return false
        launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        startActivity(launch)
        return true
    }
}
