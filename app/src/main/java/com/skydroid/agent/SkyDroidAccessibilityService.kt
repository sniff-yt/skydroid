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
    private var barParams: WindowManager.LayoutParams? = null
    private var statusTv: TextView? = null
    private var goalEt: EditText? = null
    private var actionBtn: Button? = null

    private var agentJob: Job? = null
    private var screenW = 1080
    private var screenH = 2400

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
        refreshScreenSize()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // Event-driven updates aren't required; direct vision loop grabs clean frames.
    }

    override fun onInterrupt() {
        stopAgent("Interrupted")
    }

    override fun onDestroy() {
        stopAgent("Service stopped")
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

    fun showOverlay() {
        if (cursorView != null && barView != null) return
        refreshScreenSize()

        // 1) Click-through Virtual AI Mouse Cursor layer
        val cView = CursorOverlayView(this)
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

        // 2) Minimal Material 3 Expressive draggable pill bar
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(10), dp(14), dp(12))
            background = GradientDrawable().apply {
                setColor(Color.argb(242, 20, 27, 38))
                cornerRadius = dp(24).toFloat()
                setStroke(dp(1), Color.parseColor("#2D3A52"))
            }
        }

        val topRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val title = TextView(this).apply {
            text = "⠿  SkyDroid"
            setTextColor(Color.parseColor("#6AD8FF"))
            textSize = 12f
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val status = TextView(this).apply {
            text = "Ready"
            setTextColor(Color.parseColor("#98A7C2"))
            textSize = 11f
            setPadding(0, 0, dp(10), 0)
        }
        statusTv = status

        val closeBtn = TextView(this).apply {
            text = "✕"
            setTextColor(Color.parseColor("#98A7C2"))
            textSize = 14f
            setPadding(dp(6), dp(2), dp(2), dp(2))
            setOnClickListener {
                stopAgent("Closed")
                hideOverlay()
            }
        }
        topRow.addView(title)
        topRow.addView(status)
        topRow.addView(closeBtn)

        val inputRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(8), 0, 0)
        }
        val et = EditText(this).apply {
            hint = "Tell AI what to do…"
            setHintTextColor(Color.parseColor("#6E7D96"))
            setTextColor(Color.parseColor("#EEF3FC"))
            textSize = 14f
            isSingleLine = true
            setPadding(dp(14), dp(9), dp(14), dp(9))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#1C2535"))
                cornerRadius = dp(999).toFloat()
            }
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = dp(8)
            }
        }
        goalEt = et

        val btn = Button(this).apply {
            text = "Run"
            isAllCaps = false
            textSize = 13f
            setTextColor(Color.parseColor("#002736"))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#6AD8FF"))
                cornerRadius = dp(999).toFloat()
            }
            minWidth = dp(66)
            minimumHeight = dp(38)
            setPadding(dp(14), dp(6), dp(14), dp(6))
            setOnClickListener {
                if (agentJob?.isActive == true) {
                    stopAgent("Stopped")
                } else {
                    val goal = et.text?.toString()?.trim().orEmpty()
                    if (goal.isNotEmpty()) {
                        startAgent(goal)
                    } else {
                        status.text = "Type a command"
                    }
                }
            }
        }
        actionBtn = btn

        inputRow.addView(et)
        inputRow.addView(btn)
        container.addView(topRow)
        container.addView(inputRow)

        val dm: DisplayMetrics = resources.displayMetrics
        val bParams = WindowManager.LayoutParams(
            (dm.widthPixels * 0.90f).toInt(),
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = dp(48)
        }

        // Make header draggable
        var downY = 0f
        var startY = 0
        title.setOnTouchListener { _, ev ->
            when (ev.action) {
                MotionEvent.ACTION_DOWN -> {
                    downY = ev.rawY
                    startY = bParams.y
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    bParams.y = (startY + (ev.rawY - downY).toInt()).coerceAtLeast(dp(12))
                    wm.updateViewLayout(container, bParams)
                    true
                }
                else -> false
            }
        }

        wm.addView(container, bParams)
        barView = container
        barParams = bParams
    }

    fun hideOverlay() {
        cursorView?.let { runCatching { wm.removeView(it) } }
        barView?.let { runCatching { wm.removeView(it) } }
        cursorView = null
        barView = null
        barParams = null
        statusTv = null
        goalEt = null
        actionBtn = null
    }

    private fun setStatus(msg: String, running: Boolean? = null) {
        scope.launch {
            statusTv?.text = msg
            if (running != null) {
                actionBtn?.text = if (running) "Stop" else "Run"
                (actionBtn?.background as? GradientDrawable)?.setColor(
                    Color.parseColor(if (running) "#FF8A80" else "#6AD8FF")
                )
            }
        }
    }

    fun stopAgent(reason: String = "Stopped") {
        agentJob?.cancel()
        agentJob = null
        cursorView?.hideCursor()
        setStatus(reason, running = false)
    }

    fun startAgent(goal: String) {
        showOverlay()
        agentJob?.cancel()
        val vpsUrl = Prefs.getVpsUrl(this)
        val model = Prefs.getModel(this)
        val threads = Prefs.getThreads(this)
        val speed = Prefs.getSpeed(this)
        val maxSteps = Prefs.getMaxSteps(this)
        val settleMs = Prefs.settleDelayMs(speed)

        setStatus("Starting…", running = true)
        agentJob = scope.launch {
            val history = mutableListOf<String>()
            var lastSig = ""
            var repeats = 0

            try {
                for (step in 1..maxSteps) {
                    if (!isActive) break
                    refreshScreenSize()

                    val jpg = captureScreenJpeg(maxWidth = 448, quality = 50)
                    if (jpg == null) {
                        setStatus("Retry cap…")
                        delay(300)
                        continue
                    }

                    val note = if (repeats >= 2) "Previous action repeated. Try another position or done." else ""
                    setStatus("Step $step…")

                    val (act, llmMs) = withContext(Dispatchers.IO) {
                        ollama.nextAction(vpsUrl, model, threads, goal, jpg, history, note)
                    }
                    if (!isActive) break

                    val sig = "${act.action}:${act.x.toInt()}:${act.y.toInt()}:${act.text}:${act.key}:${act.app}"
                    if (sig == lastSig) repeats++ else { lastSig = sig; repeats = 0 }

                    val summary = executeAction(act)
                    history.add(summary)
                    setStatus("[$step] $summary · ${llmMs}ms")

                    if (act.action == "done") {
                        cursorView?.hideCursor()
                        setStatus("Done (${llmMs}ms): ${act.note.ifBlank { "Complete" }}", running = false)
                        return@launch
                    }
                    if (repeats >= 4) {
                        cursorView?.hideCursor()
                        setStatus("Stopped (repeated 4x)", running = false)
                        return@launch
                    }
                    delay(settleMs)
                }
                cursorView?.hideCursor()
                setStatus("Reached max steps ($maxSteps)", running = false)
            } catch (e: kotlinx.coroutines.CancellationException) {
                // Normal cancel
            } catch (e: Exception) {
                cursorView?.hideCursor()
                setStatus("Error: ${e.message?.take(60)}", running = false)
            }
        }
    }

    private suspend fun captureScreenJpeg(maxWidth: Int, quality: Int): ByteArray? {
        // Hide cursor & bar momentarily so VLM sees the clean screen underneath
        cursorView?.visibility = View.INVISIBLE
        barView?.visibility = View.INVISIBLE
        delay(60)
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
                        if (bmp == null) {
                            cont.resume(null)
                            return
                        }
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

                    override fun onFailure(errorCode: Int) {
                        cont.resume(null)
                    }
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
            delay(150)
            dispatchTap(px, py, 45L)
            "tap(${act.x.toInt()},${act.y.toInt()})"
        }
        "double_tap" -> {
            val px = act.x / 1000f * screenW
            val py = act.y / 1000f * screenH
            cursorView?.animateTap(px, py)
            delay(140)
            dispatchTap(px, py, 40L)
            delay(80)
            dispatchTap(px, py, 40L)
            "double_tap(${act.x.toInt()},${act.y.toInt()})"
        }
        "long_press" -> {
            val px = act.x / 1000f * screenW
            val py = act.y / 1000f * screenH
            cursorView?.animateTap(px, py)
            delay(150)
            dispatchTap(px, py, 650L)
            "long_press(${act.x.toInt()},${act.y.toInt()})"
        }
        "swipe" -> {
            val x1 = act.x / 1000f * screenW
            val y1 = act.y / 1000f * screenH
            val x2 = act.x2 / 1000f * screenW
            val y2 = act.y2 / 1000f * screenH
            cursorView?.animateSwipe(x1, y1, x2, y2)
            delay(100)
            dispatchSwipe(x1, y1, x2, y2, act.ms.coerceIn(120L, 900L))
            "swipe(${act.x.toInt()},${act.y.toInt()}→${act.x2.toInt()},${act.y2.toInt()})"
        }
        "type" -> {
            cursorView?.flashKeyboardBadge(act.text)
            val ok = typeTextIntoFocused(act.text)
            if (ok) "type(${act.text.take(18)})" else "type_no_focus"
        }
        "key" -> {
            val k = act.key.lowercase().trim()
            cursorView?.flashKeyboardBadge(k.uppercase())
            pressVirtualKey(k)
            "key($k)"
        }
        "open" -> {
            val launched = launchAppByName(act.app)
            delay(650)
            if (launched) "open(${act.app})" else "open_fail(${act.app})"
        }
        "wait" -> {
            delay(act.ms)
            "wait(${act.ms}ms)"
        }
        "done" -> "done"
        else -> "noop(${act.action})"
    }

    private suspend fun dispatchTap(x: Float, y: Float, durationMs: Long): Boolean =
        suspendCancellableCoroutine { cont ->
            val p = Path().apply { moveTo(x, y) }
            val stroke = GestureDescription.StrokeDescription(p, 0L, durationMs)
            val gesture = GestureDescription.Builder().addStroke(stroke).build()
            dispatchGesture(gesture, object : GestureResultCallback() {
                override fun onCompleted(g: GestureDescription?) { cont.resume(true) }
                override fun onCancelled(g: GestureDescription?) { cont.resume(false) }
            }, null)
        }

    private suspend fun dispatchSwipe(x1: Float, y1: Float, x2: Float, y2: Float, durationMs: Long): Boolean =
        suspendCancellableCoroutine { cont ->
            val p = Path().apply {
                moveTo(x1, y1)
                lineTo(x2, y2)
            }
            val stroke = GestureDescription.StrokeDescription(p, 0L, durationMs)
            val gesture = GestureDescription.Builder().addStroke(stroke).build()
            dispatchGesture(gesture, object : GestureResultCallback() {
                override fun onCompleted(g: GestureDescription?) { cont.resume(true) }
                override fun onCancelled(g: GestureDescription?) { cont.resume(false) }
            }, null)
        }

    private fun findEditableNode(): AccessibilityNodeInfo? {
        val root = rootInActiveWindow ?: return null
        val focused = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
        if (focused != null && focused.isEditable) return focused
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        while (queue.isNotEmpty()) {
            val node = queue.removeFirst()
            if (node.isEditable && node.isVisibleToUser) return node
            for (i in 0 until node.childCount) {
                node.getChild(i)?.let { queue.add(it) }
            }
        }
        return null
    }

    private fun typeTextIntoFocused(text: String): Boolean {
        val node = findEditableNode() ?: return false
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        }
        if (node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) {
            return true
        }
        // Fallback: clipboard paste
        val cb = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cb.setPrimaryClip(ClipData.newPlainText("SkyDroid", text))
        return node.performAction(AccessibilityNodeInfo.ACTION_PASTE)
    }

    private fun pressVirtualKey(key: String) {
        when (key) {
            "back", "escape", "esc" -> performGlobalAction(GLOBAL_ACTION_BACK)
            "home" -> performGlobalAction(GLOBAL_ACTION_HOME)
            "recents", "overview" -> performGlobalAction(GLOBAL_ACTION_RECENTS)
            "notifications" -> performGlobalAction(GLOBAL_ACTION_NOTIFICATIONS)
            "enter", "return" -> {
                findEditableNode()?.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
            }
            "backspace" -> {
                val node = findEditableNode() ?: return
                val cur = node.text?.toString().orEmpty()
                if (cur.isNotEmpty()) {
                    val args = Bundle().apply {
                        putCharSequence(
                            AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,
                            cur.dropLast(1)
                        )
                    }
                    node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
                }
            }
            "space" -> {
                val node = findEditableNode() ?: return
                val cur = node.text?.toString().orEmpty()
                val args = Bundle().apply {
                    putCharSequence(
                        AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,
                        "$cur "
                    )
                }
                node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
            }
        }
    }

    private fun launchAppByName(name: String): Boolean {
        val key = name.lowercase().trim()
        val pkg = appPackages[key] ?: run {
            val pm = packageManager
            val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
            val apps = pm.queryIntentActivities(intent, 0)
            apps.firstOrNull {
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
