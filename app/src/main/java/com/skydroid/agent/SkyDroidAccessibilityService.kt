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

    private lateinit var wm: WindowManager
    private var cursorView: CursorOverlayView? = null
    private var barView: LinearLayout? = null
    private var statusTv: TextView? = null
    private var modeChip: TextView? = null
    private var goalEt: EditText? = null
    private var actionBtn: Button? = null

    private var agentJob: Job? = null
    private var screenW = 1080
    private var screenH = 2400
    private var activeGameMode = false

    private val appPackages = mapOf(
        "settings" to "com.android.settings",
        "chrome" to "com.android.chrome",
        "browser" to "com.android.chrome",
        "youtube" to "com.google.android.youtube",
        "gmail" to "com.google.android.gm",
        "maps" to "com.google.android.apps.maps",
        "play store" to "com.android.vending",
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

    fun isOverlayShowing(): Boolean = barView != null && cursorView != null

    fun syncModeFromPrefs() {
        activeGameMode = Prefs.isGameMode(this)
        cursorView?.configure(activeGameMode, Prefs.showVirtualHud(this))
        updateModeChip()
    }

    private fun updateModeChip() {
        modeChip?.apply {
            text = if (activeGameMode) "GAME" else "APP"
            setTextColor(Color.parseColor(if (activeGameMode) "#26145B" else "#002636"))
            background = GradientDrawable().apply {
                setColor(Color.parseColor(if (activeGameMode) "#CDBBFF" else "#78DCFF"))
                cornerRadius = dp(999).toFloat()
            }
        }
        val running = agentJob?.isActive == true
        if (!running) {
            (actionBtn?.background as? GradientDrawable)?.setColor(
                Color.parseColor(if (activeGameMode) "#CDBBFF" else "#78DCFF")
            )
            actionBtn?.setTextColor(Color.parseColor(if (activeGameMode) "#26145B" else "#002636"))
        }
    }

    fun showOverlay() {
        activeGameMode = Prefs.isGameMode(this)
        if (cursorView != null && barView != null) {
            cursorView?.configure(activeGameMode, Prefs.showVirtualHud(this))
            updateModeChip()
            return
        }
        refreshScreenSize()

        // 1) Click-through virtual mouse, dual-touch, and WASD keyboard HUD layer
        val cView = CursorOverlayView(this).apply {
            configure(activeGameMode, Prefs.showVirtualHud(this@SkyDroidAccessibilityService))
        }
        val cParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        )
        wm.addView(cView, cParams)
        cursorView = cView

        // 2) Material 3 Expressive draggable pill dock
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(10), dp(14), dp(12))
            background = GradientDrawable().apply {
                setColor(Color.argb(244, 16, 21, 34))
                cornerRadius = dp(28).toFloat()
                setStroke(dp(1), Color.parseColor("#2A354E"))
            }
        }

        val topRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val title = TextView(this).apply {
            text = "⠿  SkyDroid  ∞"
            setTextColor(Color.parseColor("#F1F5FF"))
            textSize = 12f
            setPadding(0, 0, dp(8), 0)
        }
        val chip = TextView(this).apply {
            textSize = 10f
            setPadding(dp(9), dp(3), dp(9), dp(3))
            setOnClickListener {
                activeGameMode = !activeGameMode
                Prefs.setGameMode(this@SkyDroidAccessibilityService, activeGameMode)
                cursorView?.configure(activeGameMode, Prefs.showVirtualHud(this@SkyDroidAccessibilityService))
                updateModeChip()
                statusTv?.text = if (activeGameMode) "Game mode · WASD + dual touch" else "App mode · Direct"
            }
        }
        modeChip = chip

        val status = TextView(this).apply {
            text = "Ready"
            setTextColor(Color.parseColor("#9AA9C7"))
            textSize = 11f
            gravity = Gravity.END
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = dp(8)
            }
        }
        statusTv = status

        val closeBtn = TextView(this).apply {
            text = "✕"
            setTextColor(Color.parseColor("#9AA9C7"))
            textSize = 15f
            setPadding(dp(6), dp(2), dp(2), dp(2))
            setOnClickListener {
                stopAgent("Closed")
                hideOverlay()
            }
        }
        topRow.addView(title)
        topRow.addView(chip)
        topRow.addView(status)
        topRow.addView(closeBtn)

        val inputRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(9), 0, 0)
        }
        val et = EditText(this).apply {
            hint = if (activeGameMode) "Game goal (e.g. survive & shoot)…" else "Tell AI what to do…"
            setHintTextColor(Color.parseColor("#6D7D99"))
            setTextColor(Color.parseColor("#F1F5FF"))
            textSize = 14f
            isSingleLine = true
            setPadding(dp(14), dp(10), dp(14), dp(10))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#1E273B"))
                cornerRadius = dp(999).toFloat()
            }
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = dp(8)
            }
        }
        goalEt = et

        val btn = Button(this).apply {
            text = "Go"
            isAllCaps = false
            textSize = 13f
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#78DCFF"))
                cornerRadius = dp(999).toFloat()
            }
            setTextColor(Color.parseColor("#002636"))
            minWidth = dp(64)
            minimumHeight = dp(40)
            setPadding(dp(14), dp(6), dp(14), dp(6))
            setOnClickListener {
                if (agentJob?.isActive == true) {
                    stopAgent("Stopped")
                } else {
                    val goal = et.text?.toString()?.trim().orEmpty()
                        .ifEmpty { if (activeGameMode) "Play the game and win" else "" }
                    if (goal.isNotEmpty()) {
                        startAgent(goal)
                    } else {
                        status.text = "Type a goal"
                    }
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
        val bParams = WindowManager.LayoutParams(
            (dm.widthPixels * 0.92f).toInt(),
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = dp(44)
        }

        // Smooth drag handle on title row
        var downY = 0f
        var startY = 0
        title.setOnTouchListener { _, ev ->
            when (ev.action) {
                MotionEvent.ACTION_DOWN -> { downY = ev.rawY; startY = bParams.y; true }
                MotionEvent.ACTION_MOVE -> {
                    bParams.y = (startY + (ev.rawY - downY).toInt()).coerceAtLeast(dp(10))
                    wm.updateViewLayout(container, bParams)
                    true
                }
                else -> false
            }
        }

        wm.addView(container, bParams)
        barView = container
    }

    fun hideOverlay() {
        cursorView?.let { runCatching { wm.removeView(it) } }
        barView?.let { runCatching { wm.removeView(it) } }
        cursorView = null
        barView = null
        statusTv = null
        modeChip = null
        goalEt = null
        actionBtn = null
    }

    private fun setStatus(msg: String, running: Boolean? = null) {
        scope.launch {
            statusTv?.text = msg
            if (running != null) {
                actionBtn?.text = if (running) "Stop" else "Go"
                if (running) {
                    (actionBtn?.background as? GradientDrawable)?.setColor(Color.parseColor("#FF8E82"))
                    actionBtn?.setTextColor(Color.parseColor("#410E0B"))
                } else {
                    updateModeChip()
                }
            }
        }
    }

    fun stopAgent(reason: String = "Stopped") {
        agentJob?.cancel()
        agentJob = null
        cursorView?.hideAll()
        setStatus(reason, running = false)
    }

    fun startAgent(goal: String) {
        showOverlay()
        agentJob?.cancel()
        val vpsUrl = Prefs.getVpsUrl(this)
        val model = Prefs.getModel(this)
        val threads = Prefs.getThreads(this)
        val speed = Prefs.getSpeed(this)
        val maxSteps = Prefs.getMaxSteps(this) // 0 = UNLIMITED
        val isGame = activeGameMode
        val settleMs = Prefs.settleDelayMs(speed, isGame)
        val capW = if (isGame) 384 else 448
        val capQ = if (isGame) 45 else 50

        setStatus(if (maxSteps == 0) "∞ Running…" else "Starting…", running = true)
        agentJob = scope.launch {
            val history = mutableListOf<String>()
            var lastSig = ""
            var repeats = 0
            var step = 0

            try {
                while (isActive && (maxSteps == 0 || step < maxSteps)) {
                    step++
                    refreshScreenSize()

                    val jpg = captureScreenJpeg(maxWidth = capW, quality = capQ)
                    if (jpg == null) {
                        setStatus("Cap retry…")
                        delay(180)
                        continue
                    }

                    val note = if (!isGame && repeats >= 2) {
                        "Previous action repeated. Try another position or done."
                    } else ""
                    setStatus(if (maxSteps == 0) "#$step/∞" else "#$step/$maxSteps")

                    val (act, llmMs) = withContext(Dispatchers.IO) {
                        ollama.nextAction(vpsUrl, model, threads, isGame, goal, jpg, history, note)
                    }
                    if (!isActive) break

                    val sig = "${act.action}:${act.x.toInt()}:${act.y.toInt()}:${act.text}:${act.key}:${act.app}"
                    if (sig == lastSig) repeats++ else { lastSig = sig; repeats = 0 }

                    val summary = executeAction(act)
                    history.add(summary)
                    setStatus("#$step $summary · ${llmMs}ms")

                    if (!isGame && act.action == "done") {
                        cursorView?.hideAll()
                        setStatus("Done (${llmMs}ms)", running = false)
                        return@launch
                    }
                    if (!isGame && repeats >= 4) {
                        cursorView?.hideAll()
                        setStatus("Stopped (loop)", running = false)
                        return@launch
                    }
                    delay(settleMs)
                }
                cursorView?.hideAll()
                setStatus("Done ($step steps)", running = false)
            } catch (_: kotlinx.coroutines.CancellationException) {
                // Normal stop
            } catch (e: Exception) {
                cursorView?.hideAll()
                setStatus("Err: ${e.message?.take(36)}", running = false)
            }
        }
    }

    private suspend fun captureScreenJpeg(maxWidth: Int, quality: Int): ByteArray? {
        cursorView?.visibility = View.INVISIBLE
        barView?.visibility = View.INVISIBLE
        delay(if (activeGameMode) 28L else 55L)
        val result = suspendCancellableCoroutine<ByteArray?> { cont ->
            takeScreenshot(
                Display.DEFAULT_DISPLAY,
                mainExecutor,
                object : TakeScreenshotCallback {
                    override fun onSuccess(screenshot: ScreenshotResult) {
                        val hw = screenshot.hardwareBuffer
                        val bmp = Bitmap.wrapHardwareBuffer(hw, screenshot.colorSpace)
                            ?.copy(Bitmap.Config.ARGB_8888, false)
                        hw.close()
                        if (bmp == null) { cont.resume(null); return }
                        val scaled = if (bmp.width > maxWidth) {
                            val h = (bmp.height * (maxWidth.toFloat() / bmp.width)).toInt().coerceAtLeast(1)
                            Bitmap.createScaledBitmap(bmp, maxWidth, h, true).also {
                                if (it !== bmp) bmp.recycle()
                            }
                        } else bmp
                        val out = ByteArrayOutputStream()
                        scaled.compress(Bitmap.CompressFormat.JPEG, quality, out)
                        scaled.recycle()
                        cont.resume(out.toByteArray())
                    }
                    override fun onFailure(errorCode: Int) = cont.resume(null)
                }
            )
        }
        cursorView?.visibility = View.VISIBLE
        barView?.visibility = View.VISIBLE
        return result
    }

    private suspend fun executeAction(act: AgentAction): String = when (act.action) {
        "tap" -> {
            val px = act.x / 1000f * screenW
            val py = act.y / 1000f * screenH
            cursorView?.animateTap(px, py)
            delay(if (activeGameMode) 55L else 130L)
            dispatchTap(px, py, 40L)
            "tap(${act.x.toInt()},${act.y.toInt()})"
        }
        "double_tap" -> {
            val px = act.x / 1000f * screenW
            val py = act.y / 1000f * screenH
            cursorView?.animateTap(px, py)
            delay(90)
            dispatchTap(px, py, 35L)
            delay(70)
            dispatchTap(px, py, 35L)
            "2x(${act.x.toInt()},${act.y.toInt()})"
        }
        "rapid_tap" -> {
            val px = act.x / 1000f * screenW
            val py = act.y / 1000f * screenH
            val n = act.count.coerceIn(2, 12)
            val gap = act.ms.coerceIn(45L, 260L)
            cursorView?.animateTap(px, py, gap * n)
            repeat(n) {
                dispatchTap(px, py, 32L)
                delay(gap)
            }
            "rapid×$n"
        }
        "long_press", "hold" -> {
            val px = act.x / 1000f * screenW
            val py = act.y / 1000f * screenH
            val dur = if (act.action == "hold") act.ms.coerceIn(150L, 4000L) else 650L
            cursorView?.animateTap(px, py, dur)
            dispatchTap(px, py, dur)
            "hold(${dur}ms)"
        }
        "swipe" -> {
            val x1 = act.x / 1000f * screenW
            val y1 = act.y / 1000f * screenH
            val x2 = act.x2 / 1000f * screenW
            val y2 = act.y2 / 1000f * screenH
            val dur = act.ms.coerceIn(80L, 1200L)
            cursorView?.animateSwipe(x1, y1, x2, y2, dur)
            dispatchSwipe(x1, y1, x2, y2, dur)
            "swipe"
        }
        "dual" -> {
            val x1 = act.x / 1000f * screenW
            val y1 = act.y / 1000f * screenH
            val x2 = act.x2 / 1000f * screenW
            val y2 = act.y2 / 1000f * screenH
            val dur = act.ms.coerceIn(120L, 2500L)
            cursorView?.animateDualTouch(x1, y1, x2, y2, dur)
            dispatchDualTouch(x1, y1, x2, y2, dur)
            "dual(${dur}ms)"
        }
        "type" -> {
            cursorView?.flashKey(act.text, act.text)
            val ok = typeTextIntoFocused(act.text)
            if (ok) "type(${act.text.take(14)})" else "no_focus"
        }
        "key" -> {
            val k = act.key.lowercase().trim()
            cursorView?.flashKey(k, k.uppercase())
            pressVirtualKey(k, act.ms.coerceIn(120L, 1500L))
            "key($k)"
        }
        "open" -> {
            val launched = launchAppByName(act.app)
            delay(600)
            if (launched) "open(${act.app})" else "no_app(${act.app})"
        }
        "wait" -> {
            delay(act.ms)
            "wait(${act.ms}ms)"
        }
        "done" -> "done"
        else -> "noop"
    }

    private suspend fun dispatchTap(x: Float, y: Float, durationMs: Long): Boolean =
        suspendCancellableCoroutine { cont ->
            val p = Path().apply { moveTo(x, y) }
            val stroke = GestureDescription.StrokeDescription(p, 0L, durationMs)
            dispatchGesture(GestureDescription.Builder().addStroke(stroke).build(), object : GestureResultCallback() {
                override fun onCompleted(g: GestureDescription?) = cont.resume(true)
                override fun onCancelled(g: GestureDescription?) = cont.resume(false)
            }, null)
        }

    private suspend fun dispatchSwipe(x1: Float, y1: Float, x2: Float, y2: Float, durationMs: Long): Boolean =
        suspendCancellableCoroutine { cont ->
            val p = Path().apply { moveTo(x1, y1); lineTo(x2, y2) }
            val stroke = GestureDescription.StrokeDescription(p, 0L, durationMs)
            dispatchGesture(GestureDescription.Builder().addStroke(stroke).build(), object : GestureResultCallback() {
                override fun onCompleted(g: GestureDescription?) = cont.resume(true)
                override fun onCancelled(g: GestureDescription?) = cont.resume(false)
            }, null)
        }

    /** Simultaneous 2-finger gesture (e.g. left thumb joystick + right thumb shoot/jump). */
    private suspend fun dispatchDualTouch(
        x1: Float, y1: Float, x2: Float, y2: Float, durationMs: Long
    ): Boolean = suspendCancellableCoroutine { cont ->
        val p1 = Path().apply { moveTo(x1, y1) }
        val p2 = Path().apply { moveTo(x2, y2) }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(p1, 0L, durationMs))
            .addStroke(GestureDescription.StrokeDescription(p2, 0L, durationMs))
            .build()
        dispatchGesture(gesture, object : GestureResultCallback() {
            override fun onCompleted(g: GestureDescription?) = cont.resume(true)
            override fun onCancelled(g: GestureDescription?) = cont.resume(false)
        }, null)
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
        // In Game Mode, map WASD / Arrow / Space / Fire directly to virtual joystick & action buttons
        if (activeGameMode) {
            val cx = 0.20f * screenW
            val cy = 0.76f * screenH
            val r = 0.13f * screenW.coerceAtMost(screenH)
            when (key) {
                "w", "up" -> { cursorView?.animateSwipe(cx, cy, cx, cy - r, holdMs); dispatchSwipe(cx, cy, cx, cy - r, holdMs); return }
                "s", "down" -> { cursorView?.animateSwipe(cx, cy, cx, cy + r, holdMs); dispatchSwipe(cx, cy, cx, cy + r, holdMs); return }
                "a", "left" -> { cursorView?.animateSwipe(cx, cy, cx - r, cy, holdMs); dispatchSwipe(cx, cy, cx - r, cy, holdMs); return }
                "d", "right" -> { cursorView?.animateSwipe(cx, cy, cx + r, cy, holdMs); dispatchSwipe(cx, cy, cx + r, cy, holdMs); return }
                "space", "jump" -> { val x = 0.84f * screenW; val y = 0.78f * screenH; cursorView?.animateTap(x, y); dispatchTap(x, y, 50L); return }
                "fire", "attack", "e", "f" -> { val x = 0.78f * screenW; val y = 0.66f * screenH; cursorView?.animateTap(x, y, holdMs); dispatchTap(x, y, holdMs.coerceAtMost(500L)); return }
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
