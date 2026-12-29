package com.skydroid.agent

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.util.TypedValue
import android.view.Display
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.animation.OvershootInterpolator
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.app.NotificationCompat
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
        private const val NOTIF_CHANNEL_ID = "skydroid_island"
        private const val NOTIF_ID = 4201
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val ollama = OllamaClient()
    private val annotator = AiFrameAnnotator()

    private lateinit var wm: WindowManager
    private lateinit var nm: NotificationManager

    private var islandRoot: LinearLayout? = null
    private var islandParams: WindowManager.LayoutParams? = null
    private var collapsedPill: LinearLayout? = null
    private var expandedPanel: LinearLayout? = null
    private var statusDot: View? = null
    private var pillLabel: TextView? = null
    private var drawerStatus: TextView? = null
    private var modeChip: TextView? = null
    private var goalEt: EditText? = null
    private var actionBtn: Button? = null

    private var agentJob: Job? = null
    private var screenW = 1080
    private var screenH = 2400
    private var activeGameMode = false
    private var isExpanded = false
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
        nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        ensureNotifChannel()
        activeGameMode = Prefs.isGameMode(this)
        refreshScreenSize()
        ChatStore.add(ChatRole.SYSTEM, "Accessibility service connected (${screenW}x${screenH})")
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit

    override fun onInterrupt() {
        stopAgent("Interrupted")
    }

    override fun onDestroy() {
        stopAgent("Stopped")
        hideOverlay()
        runCatching { nm.cancel(NOTIF_ID) }
        scope.cancel()
        instance = null
        super.onDestroy()
    }

    private fun ensureNotifChannel() {
        val ch = NotificationChannel(
            NOTIF_CHANNEL_ID,
            "SkyDroid Live Status",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "Live status pill for Origin Island / Dynamic Island"
            setShowBadge(false)
        }
        nm.createNotificationChannel(ch)
    }

    private fun updateLiveNotification(text: String) {
        runCatching {
            val pi = PendingIntent.getActivity(
                this,
                0,
                Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
            val builder = NotificationCompat.Builder(this, NOTIF_CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_spark)
                .setContentTitle("SkyDroid")
                .setContentText(text)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setSilent(true)
                .setCategory(Notification.CATEGORY_STATUS)
                .setContentIntent(pi)
            val notif = builder.build()
            nm.notify(NOTIF_ID, notif)
        }
    }

    private fun refreshScreenSize() {
        val bounds = wm.currentWindowMetrics.bounds
        screenW = bounds.width().coerceAtLeast(1)
        screenH = bounds.height().coerceAtLeast(1)
    }

    /** Measures the exact bottom of Vivo Origin Island / camera cutout so we dock directly underneath it. */
    private fun getIslandTopOffsetPx(): Int {
        val cutout = wm.currentWindowMetrics.windowInsets.displayCutout
        val bottom = cutout?.boundingRects?.maxOfOrNull { it.bottom } ?: cutout?.safeInsetTop ?: 0
        return if (bottom > 0) bottom + dp(4) else dp(38)
    }

    private fun dp(v: Int): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), resources.displayMetrics).toInt()

    fun isOverlayShowing(): Boolean = islandRoot != null

    fun syncModeFromPrefs() {
        activeGameMode = Prefs.isGameMode(this)
        updateModeChip()
    }

    private fun setIslandFocusable(focusable: Boolean) {
        val root = islandRoot ?: return
        val params = islandParams ?: return
        val baseFlags = WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
        val nextFlags = if (focusable) baseFlags else baseFlags or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
        if (params.flags != nextFlags) {
            params.flags = nextFlags
            runCatching { wm.updateViewLayout(root, params) }
        }
        if (!focusable) {
            goalEt?.let { et ->
                et.clearFocus()
                val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
                imm.hideSoftInputFromWindow(et.windowToken, 0)
            }
        }
    }

    private fun setExpanded(expand: Boolean, focusInput: Boolean = false) {
        isExpanded = expand
        val panel = expandedPanel ?: return
        val pill = collapsedPill ?: return
        if (expand) {
            pill.visibility = View.GONE
            panel.visibility = View.VISIBLE
            panel.alpha = 0f
            panel.scaleX = 0.72f
            panel.scaleY = 0.72f
            panel.animate()
                .alpha(1f)
                .scaleX(1f)
                .scaleY(1f)
                .setDuration(240L)
                .setInterpolator(OvershootInterpolator(1.08f))
                .start()
            if (focusInput) {
                setIslandFocusable(true)
                goalEt?.postDelayed({
                    goalEt?.requestFocus()
                    val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
                    goalEt?.let { imm.showSoftInput(it, InputMethodManager.SHOW_IMPLICIT) }
                }, 140L)
            }
        } else {
            setIslandFocusable(false)
            panel.visibility = View.GONE
            pill.visibility = View.VISIBLE
            pill.scaleX = 0.85f
            pill.animate().scaleX(1f).setDuration(180L).setInterpolator(OvershootInterpolator(1.1f)).start()
        }
    }

    private fun updateModeChip() {
        modeChip?.apply {
            text = if (activeGameMode) "Game" else "App"
            setTextColor(Color.parseColor(if (activeGameMode) "#EAE4FF" else "#D7E6FF"))
            background = GradientDrawable().apply {
                setColor(Color.parseColor(if (activeGameMode) "#3D2B6E" else "#1C3A6B"))
                cornerRadius = dp(999).toFloat()
            }
        }
    }

    /**
     * Docks a sleek jet-black Dynamic Island / Vivo Origin Island capsule right under the camera cutout.
     * Tap the pill to expand the command input; any prompt entered syncs live into the Chat Area.
     */
    fun showOverlay(startExpanded: Boolean = false) {
        activeGameMode = Prefs.isGameMode(this)
        if (islandRoot != null) {
            updateModeChip()
            if (startExpanded) setExpanded(true, focusInput = true)
            return
        }
        refreshScreenSize()

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
        }

        // 1) Collapsed Origin Island capsule (tucked right beneath Vivo Origin Island / camera cutout)
        val pill = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(6), dp(12), dp(6))
            background = GradientDrawable().apply {
                setColor(Color.rgb(6, 8, 12))
                cornerRadius = dp(999).toFloat()
                setStroke(dp(1), Color.parseColor("#2A3244"))
            }
            setOnClickListener { setExpanded(true, focusInput = true) }
        }

        val dot = View(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(8), dp(8)).apply { marginEnd = dp(7) }
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#AECBFA"))
            }
        }
        statusDot = dot

        val pLabel = TextView(this).apply {
            text = "SkyDroid"
            setTextColor(Color.parseColor("#ECEFF8"))
            textSize = 11.5f
            isSingleLine = true
        }
        pillLabel = pLabel
        pill.addView(dot)
        pill.addView(pLabel)

        // 2) Expanded Origin Island drawer (morphs right underneath the cutout)
        val drawer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            setPadding(dp(14), dp(11), dp(14), dp(12))
            background = GradientDrawable().apply {
                setColor(Color.argb(248, 8, 10, 16))
                cornerRadius = dp(26).toFloat()
                setStroke(dp(1), Color.parseColor("#343D52"))
            }
        }

        val topRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val title = TextView(this).apply {
            text = "SkyDroid"
            setTextColor(Color.parseColor("#ECEFF8"))
            textSize = 12f
            setPadding(0, 0, dp(8), 0)
        }

        val chip = TextView(this).apply {
            textSize = 11f
            setPadding(dp(9), dp(3), dp(9), dp(3))
            setOnClickListener {
                activeGameMode = !activeGameMode
                Prefs.setGameMode(this@SkyDroidAccessibilityService, activeGameMode)
                updateModeChip()
                setStatus(if (activeGameMode) "Game mode" else "App mode")
            }
        }
        modeChip = chip

        val dStatus = TextView(this).apply {
            text = "Ready"
            setTextColor(Color.parseColor("#9AA5BE"))
            textSize = 11f
            gravity = Gravity.END
            isSingleLine = true
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = dp(8)
                marginEnd = dp(8)
            }
        }
        drawerStatus = dStatus

        val collapseBtn = TextView(this).apply {
            text = "⌃"
            setTextColor(Color.parseColor("#9AA5BE"))
            textSize = 16f
            setPadding(dp(6), 0, dp(6), 0)
            setOnClickListener { setExpanded(false) }
        }

        val closeBtn = TextView(this).apply {
            text = "✕"
            setTextColor(Color.parseColor("#9AA5BE"))
            textSize = 13f
            setPadding(dp(4), 0, dp(2), 0)
            setOnClickListener {
                stopAgent("Closed")
                hideOverlay()
            }
        }

        topRow.addView(title)
        topRow.addView(chip)
        topRow.addView(dStatus)
        topRow.addView(collapseBtn)
        topRow.addView(closeBtn)

        val inputRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(9), 0, 0)
        }

        val et = EditText(this).apply {
            hint = "Ask or command…"
            setHintTextColor(Color.parseColor("#6E7891"))
            setTextColor(Color.parseColor("#ECEFF8"))
            textSize = 13.5f
            isSingleLine = true
            imeOptions = EditorInfo.IME_ACTION_SEND
            setPadding(dp(14), dp(9), dp(14), dp(9))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#1B202C"))
                cornerRadius = dp(999).toFloat()
            }
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = dp(8)
            }
            setOnClickListener {
                setIslandFocusable(true)
                requestFocus()
                postDelayed({
                    val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
                    imm.showSoftInput(this, InputMethodManager.SHOW_IMPLICIT)
                }, 80L)
            }
            setOnEditorActionListener { _, actionId, _ ->
                if (actionId == EditorInfo.IME_ACTION_SEND || actionId == EditorInfo.IME_ACTION_GO || actionId == EditorInfo.IME_ACTION_DONE) {
                    submitFromIsland()
                    true
                } else false
            }
        }
        goalEt = et

        val btn = Button(this).apply {
            text = "Go"
            isAllCaps = false
            textSize = 13f
            setTextColor(Color.parseColor("#072756"))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#AECBFA"))
                cornerRadius = dp(999).toFloat()
            }
            minWidth = dp(58)
            minimumHeight = dp(38)
            setPadding(dp(12), dp(4), dp(12), dp(4))
            setOnClickListener {
                if (agentJob?.isActive == true) {
                    stopAgent("Stopped")
                } else {
                    submitFromIsland()
                }
            }
        }
        actionBtn = btn
        updateModeChip()

        inputRow.addView(et)
        inputRow.addView(btn)
        drawer.addView(topRow)
        drawer.addView(inputRow)

        root.addView(pill, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        root.addView(drawer, LinearLayout.LayoutParams((resources.displayMetrics.widthPixels * 0.92f).toInt(), LinearLayout.LayoutParams.WRAP_CONTENT))

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = getIslandTopOffsetPx()
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }

        wm.addView(root, params)
        islandRoot = root
        islandParams = params
        collapsedPill = pill
        expandedPanel = drawer

        updateLiveNotification("Island active · Ready")
        if (startExpanded) {
            setExpanded(true, focusInput = true)
        }
    }

    private fun submitFromIsland() {
        val raw = goalEt?.text?.toString()?.trim().orEmpty()
        val goal = raw.ifEmpty { if (activeGameMode) "Play the game and keep progressing" else "" }
        if (goal.isEmpty()) {
            setStatus("Type a command")
            return
        }
        goalEt?.setText("")
        setExpanded(false)
        // Always mirror prompts typed in the Dynamic/Origin Island into the Chat Area!
        ChatStore.add(ChatRole.USER_ISLAND, goal, tag = "Island")
        startAgent(goal, fromIsland = true)
    }

    fun hideOverlay() {
        islandRoot?.let { runCatching { wm.removeView(it) } }
        islandRoot = null
        islandParams = null
        collapsedPill = null
        expandedPanel = null
        statusDot = null
        pillLabel = null
        drawerStatus = null
        modeChip = null
        goalEt = null
        actionBtn = null
        runCatching { nm.cancel(NOTIF_ID) }
    }

    private fun setStatus(msg: String, running: Boolean? = null, isError: Boolean = false) {
        scope.launch {
            pillLabel?.text = msg
            drawerStatus?.text = msg
            (statusDot?.background as? GradientDrawable)?.setColor(
                Color.parseColor(
                    when {
                        isError -> "#F7B1AE"
                        running == true -> if (activeGameMode) "#CFC3FF" else "#93E3B8"
                        else -> "#AECBFA"
                    }
                )
            )
            if (running != null) {
                actionBtn?.text = if (running) "Stop" else "Go"
                (actionBtn?.background as? GradientDrawable)?.setColor(
                    Color.parseColor(if (running) "#F7B1AE" else "#AECBFA")
                )
                actionBtn?.setTextColor(Color.parseColor(if (running) "#561310" else "#072756"))
            }
            updateLiveNotification(msg)
        }
    }

    fun stopAgent(reason: String = "Stopped") {
        val wasRunning = agentJob?.isActive == true
        agentJob?.cancel()
        agentJob = null
        annotator.reset()
        setStatus(reason, running = false)
        if (wasRunning) {
            ChatStore.add(ChatRole.SYSTEM, reason)
        }
    }

    fun startAgent(goal: String, fromIsland: Boolean = false) {
        showOverlay(startExpanded = false)
        setIslandFocusable(false)
        agentJob?.cancel()
        annotator.reset()

        if (!fromIsland) {
            ChatStore.add(ChatRole.USER_APP, goal, tag = if (activeGameMode) "Game" else "App")
        }

        val vpsUrl = Prefs.getVpsUrl(this)
        if (vpsUrl.isEmpty()) {
            ChatStore.add(ChatRole.ERROR, "No server URL configured. Go to Setup and tap Connect.")
            setStatus("Set server", running = false, isError = true)
            return
        }

        val model = Prefs.getModel(this)
        val threads = Prefs.getThreads(this)
        val speed = Prefs.getSpeed(this)
        val maxSteps = Prefs.getMaxSteps(this)
        val isGame = activeGameMode
        val settleMs = Prefs.settleDelayMs(speed, isGame)
        // Proportional longest-side cap = ~3.8x fewer vision tokens than width-only 448x996!
        val maxSide = if (isGame) 416 else 512
        val capQ = if (isGame) 50 else 58

        setStatus("Starting…", running = true)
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

                    val tCap = System.currentTimeMillis()
                    val (jpg, errMsg) = captureAnnotatedAiJpeg(maxSide, capQ, isGame)
                    val capMs = System.currentTimeMillis() - tCap
                    if (jpg == null) {
                        capFailures++
                        setStatus(errMsg, isError = true)
                        ChatStore.add(ChatRole.ERROR, "Screenshot failed ($capFailures/6): $errMsg")
                        if (capFailures >= 6) {
                            setStatus("Cap fail", running = false, isError = true)
                            return@launch
                        }
                        delay(500)
                        continue
                    }
                    capFailures = 0

                    val uiHints = if (isGame) "" else collectUiHints()
                    val note = if (!isGame && repeats >= 2) {
                        "Last action repeated. Try a different coordinate, swipe, or done."
                    } else ""

                    setStatus(if (maxSteps == 0) "#$step · AI" else "$step/$maxSteps · AI")

                    val (act, rawReply, llmMs) = withContext(Dispatchers.IO) {
                        ollama.nextAction(vpsUrl, model, threads, isGame, goal, jpg, history, uiHints, note)
                    }
                    if (!isActive) break

                    val sig = "${act.action}:${act.x.toInt()}:${act.y.toInt()}:${act.text}:${act.key}:${act.app}"
                    if (sig == lastSig) repeats++ else { lastSig = sig; repeats = 0 }

                    val summary = executeAction(act)
                    history.add(summary)
                    setStatus("#$step · ${llmMs}ms", running = true)
                    ChatStore.add(
                        ChatRole.ACTION,
                        "$summary\n$rawReply",
                        latencyMs = llmMs,
                        tag = "Step $step · cap ${capMs}ms · ${jpg.size / 1024}KB"
                    )

                    if (!isGame && act.action == "done") {
                        val doneMsg = act.note.ifBlank { "Task completed." }
                        ChatStore.add(ChatRole.AI, doneMsg, latencyMs = llmMs, tag = "Done")
                        setStatus("Done · ${llmMs}ms", running = false)
                        return@launch
                    }
                    if (!isGame && repeats >= 4) {
                        ChatStore.add(ChatRole.SYSTEM, "Stopped automatically (same action repeated 4x).")
                        setStatus("Stuck · stopped", running = false)
                        return@launch
                    }
                    delay(settleMs)
                }
                ChatStore.add(ChatRole.SYSTEM, "Completed $step steps.")
                setStatus("Done ($step)", running = false)
            } catch (_: kotlinx.coroutines.CancellationException) {
                // Cancelled cleanly
            } catch (e: Exception) {
                val msg = e.message ?: "Unknown error"
                ChatStore.add(ChatRole.ERROR, msg)
                setStatus("Error", running = false, isError = true)
            }
        }
    }

    /** Fast local UI-tree element summary (takes <3ms, helps 2B model hit buttons on step 1). */
    private fun collectUiHints(limit: Int = 12): String {
        val root = rootInActiveWindow ?: return ""
        val out = mutableListOf<String>()
        val rect = Rect()
        val q = ArrayDeque<AccessibilityNodeInfo>()
        q.add(root)
        while (q.isNotEmpty() && out.size < limit) {
            val node = q.removeFirst()
            val label = (node.text?.toString() ?: node.contentDescription?.toString() ?: "").trim()
            if (label.isNotEmpty() && label.length <= 24 && (node.isClickable || node.isEditable)) {
                node.getBoundsInScreen(rect)
                if (rect.width() > 8 && rect.height() > 8 && rect.centerX() in 0..screenW && rect.centerY() in 0..screenH) {
                    val nx = (rect.centerX() * 1000 / screenW.coerceAtLeast(1))
                    val ny = (rect.centerY() * 1000 / screenH.coerceAtLeast(1))
                    out.add("$label@($nx,$ny)")
                }
            }
            for (i in 0 until node.childCount) {
                node.getChild(i)?.let { q.add(it) }
            }
        }
        return out.joinToString(", ")
    }

    private suspend fun captureAnnotatedAiJpeg(
        maxSide: Int,
        quality: Int,
        gameMode: Boolean
    ): Pair<ByteArray?, String> {
        val elapsed = System.currentTimeMillis() - lastScreenshotAt
        if (elapsed < 1050L) {
            delay(1050L - elapsed)
        }
        islandRoot?.visibility = View.INVISIBLE
        delay(25L)
        val result = suspendCancellableCoroutine<Pair<ByteArray?, String>> { cont ->
            takeScreenshot(
                Display.DEFAULT_DISPLAY,
                mainExecutor,
                object : TakeScreenshotCallback {
                    override fun onSuccess(screenshot: ScreenshotResult) {
                        lastScreenshotAt = System.currentTimeMillis()
                        try {
                            val hw = screenshot.hardwareBuffer
                            val wrapped = try {
                                Bitmap.wrapHardwareBuffer(hw, screenshot.colorSpace)
                            } catch (_: Throwable) {
                                Bitmap.wrapHardwareBuffer(hw, null)
                            }
                            val soft = wrapped?.copy(Bitmap.Config.ARGB_8888, false)
                            hw.close()
                            if (soft == null) {
                                cont.resume(null to "Blank frame (FLAG_SECURE?)")
                                return
                            }
                            val longest = maxOf(soft.width, soft.height).coerceAtLeast(1)
                            val scaled = if (longest > maxSide) {
                                val s = maxSide.toFloat() / longest
                                val nw = (soft.width * s).toInt().coerceAtLeast(1)
                                val nh = (soft.height * s).toInt().coerceAtLeast(1)
                                Bitmap.createScaledBitmap(soft, nw, nh, true).also {
                                    if (it !== soft) soft.recycle()
                                }
                            } else soft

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
                            ERROR_TAKE_SCREENSHOT_INVALID_DISPLAY -> "Invalid display"
                            else -> "Code $errorCode"
                        }
                        if (errorCode == ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT) {
                            lastScreenshotAt = System.currentTimeMillis()
                        }
                        cont.resume(null to reason)
                    }
                }
            )
        }
        islandRoot?.visibility = View.VISIBLE
        return result
    }

    private suspend fun executeAction(act: AgentAction): String = when (act.action) {
        "tap" -> {
            annotator.recordTap(act.x, act.y)
            val ok = dispatchTap(act.x / 1000f * screenW, act.y / 1000f * screenH, 48L)
            if (ok) "tap(${act.x.toInt()},${act.y.toInt()})" else "tap_FAIL"
        }
        "double_tap" -> {
            annotator.recordTap(act.x, act.y)
            val px = act.x / 1000f * screenW
            val py = act.y / 1000f * screenH
            dispatchTap(px, py, 40L)
            delay(70)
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
            val dur = if (act.action == "hold") act.ms.coerceIn(150L, 4000L) else 650L
            val ok = dispatchTap(act.x / 1000f * screenW, act.y / 1000f * screenH, dur)
            if (ok) "hold ${dur}ms" else "hold_FAIL"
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
            if (ok) "swipe" else "swipe_FAIL"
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
            if (ok) "dual" else "dual_FAIL"
        }
        "type" -> {
            annotator.recordKey(act.text.take(10))
            if (typeTextIntoFocused(act.text)) "type(${act.text.take(14)})" else "no_input_focus"
        }
        "key" -> {
            val k = act.key.lowercase().trim()
            annotator.recordKey(k)
            pressVirtualKey(k, act.ms.coerceIn(120L, 1500L))
            "key($k)"
        }
        "open" -> {
            val launched = launchAppByName(act.app)
            delay(500)
            if (launched) "open(${act.app})" else "open_FAIL(${act.app})"
        }
        "wait" -> {
            delay(act.ms)
            "wait ${act.ms}ms"
        }
        "done" -> "done"
        else -> "noop(${act.action})"
    }

    /** Small non-zero line segment improves tap reliability on Vivo/MediaTek/Samsung ROMs. */
    private suspend fun dispatchTap(x: Float, y: Float, durationMs: Long): Boolean =
        suspendCancellableCoroutine { cont ->
            val sx = x.coerceIn(1f, (screenW - 2).toFloat())
            val sy = y.coerceIn(1f, (screenH - 2).toFloat())
            val p = Path().apply {
                moveTo(sx, sy)
                lineTo(sx + 0.5f, sy + 0.5f)
            }
            val stroke = GestureDescription.StrokeDescription(p, 0L, durationMs)
            val sent = dispatchGesture(
                GestureDescription.Builder().addStroke(stroke).build(),
                object : GestureResultCallback() {
                    override fun onCompleted(g: GestureDescription?) { if (cont.isActive) cont.resume(true) }
                    override fun onCancelled(g: GestureDescription?) { if (cont.isActive) cont.resume(false) }
                },
                null
            )
            if (!sent && cont.isActive) cont.resume(false)
        }

    private suspend fun dispatchSwipe(x1: Float, y1: Float, x2: Float, y2: Float, durationMs: Long): Boolean =
        suspendCancellableCoroutine { cont ->
            val p = Path().apply {
                moveTo(x1.coerceIn(1f, (screenW - 2).toFloat()), y1.coerceIn(1f, (screenH - 2).toFloat()))
                lineTo(x2.coerceIn(1f, (screenW - 2).toFloat()), y2.coerceIn(1f, (screenH - 2).toFloat()))
            }
            val stroke = GestureDescription.StrokeDescription(p, 0L, durationMs)
            val sent = dispatchGesture(
                GestureDescription.Builder().addStroke(stroke).build(),
                object : GestureResultCallback() {
                    override fun onCompleted(g: GestureDescription?) { if (cont.isActive) cont.resume(true) }
                    override fun onCancelled(g: GestureDescription?) { if (cont.isActive) cont.resume(false) }
                },
                null
            )
            if (!sent && cont.isActive) cont.resume(false)
        }

    private suspend fun dispatchDualTouch(
        x1: Float, y1: Float, x2: Float, y2: Float, durationMs: Long
    ): Boolean = suspendCancellableCoroutine { cont ->
        val p1 = Path().apply { moveTo(x1, y1); lineTo(x1 + 0.5f, y1 + 0.5f) }
        val p2 = Path().apply { moveTo(x2, y2); lineTo(x2 + 0.5f, y2 + 0.5f) }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(p1, 0L, durationMs))
            .addStroke(GestureDescription.StrokeDescription(p2, 0L, durationMs))
            .build()
        val sent = dispatchGesture(
            gesture,
            object : GestureResultCallback() {
                override fun onCompleted(g: GestureDescription?) { if (cont.isActive) cont.resume(true) }
                override fun onCancelled(g: GestureDescription?) { if (cont.isActive) cont.resume(false) }
            },
            null
        )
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
