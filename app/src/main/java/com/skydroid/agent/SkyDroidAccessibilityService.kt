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
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.text.InputType
import android.util.TypedValue
import android.view.Display
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import android.view.animation.OvershootInterpolator
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.app.NotificationCompat
import androidx.core.app.RemoteInput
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
        private const val NOTIF_CHANNEL_ID = "skydroid_live"
        private const val NOTIF_ID = 4201
    }

    private data class ExternalTarget(
        val windowId: Int,
        val pkg: String,
        val root: AccessibilityNodeInfo
    )

    private val mainHandler = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val aiClient = AiClient()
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

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        ensureNotifChannel()
        activeGameMode = Prefs.isGameMode(this)
        refreshScreenSize()
        ChatStore.add(ChatRole.SYSTEM, "Accessibility connected (${screenW}x${screenH})")
        updateLiveNotification("Ready", running = false)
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

    fun isAgentRunning(): Boolean = agentJob?.isActive == true

    private fun ensureNotifChannel() {
        val ch = NotificationChannel(
            NOTIF_CHANNEL_ID,
            "SkyDroid Live Updates",
            NotificationManager.IMPORTANCE_DEFAULT
        ).apply {
            description = "Live status and quick reply for SkyDroid"
            setSound(null, null)
            enableVibration(false)
            setShowBadge(false)
        }
        nm.createNotificationChannel(ch)
    }

    private fun updateLiveNotification(text: String, running: Boolean = isAgentRunning()) {
        runCatching {
            val openPi = PendingIntent.getActivity(
                this,
                0,
                Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )

            val replyIntent = Intent(this, NotificationReplyReceiver::class.java)
                .setAction(NotificationReplyReceiver.ACTION_REPLY)
            val replyPi = PendingIntent.getBroadcast(
                this,
                1,
                replyIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0
            )
            val remoteInput = RemoteInput.Builder(NotificationReplyReceiver.KEY_TEXT_REPLY)
                .setLabel("Command SkyDroid…")
                .build()
            val replyAction = NotificationCompat.Action.Builder(
                R.drawable.ic_send,
                "Command",
                replyPi
            ).addRemoteInput(remoteInput).build()

            val extras = Bundle().apply {
                putBoolean("android.requestPromotedOngoing", true)
            }

            val builder = NotificationCompat.Builder(this, NOTIF_CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_spark)
                .setContentTitle(if (running) "SkyDroid running" else "SkyDroid")
                .setContentText(text)
                .setColor(Color.parseColor("#4E8DF5"))
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setSilent(true)
                .setCategory(Notification.CATEGORY_PROGRESS)
                .setContentIntent(openPi)
                .addAction(replyAction)
                .addExtras(extras)

            if (running) {
                val stopPi = PendingIntent.getBroadcast(
                    this,
                    2,
                    Intent(this, NotificationReplyReceiver::class.java).setAction(NotificationReplyReceiver.ACTION_STOP),
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
                )
                builder.addAction(R.drawable.ic_stop, "Stop", stopPi)
                builder.setProgress(0, 0, true)
            }

            val notif = builder.build()
            if (Build.VERSION.SDK_INT >= 36) {
                runCatching {
                    val m = notif.javaClass.getMethod("setShortCriticalText", CharSequence::class.java)
                    m.invoke(notif, text.take(14))
                }
            }
            nm.notify(NOTIF_ID, notif)
        }
    }

    /** Uses maximumWindowMetrics (Joyride pattern) so coordinates always match physical gesture space. */
    private fun refreshScreenSize() {
        val bounds = wm.maximumWindowMetrics.bounds
        screenW = bounds.width().coerceAtLeast(1)
        screenH = bounds.height().coerceAtLeast(1)
    }

    private fun getIslandTopOffsetPx(): Int {
        val cutout = wm.maximumWindowMetrics.windowInsets.displayCutout
        val bottom = cutout?.boundingRects?.maxOfOrNull { it.bottom } ?: cutout?.safeInsetTop ?: 0
        return if (bottom > 0) bottom + dp(6) else dp(38)
    }

    private fun dp(v: Int): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), resources.displayMetrics).toInt()

    fun isOverlayShowing(): Boolean = islandRoot != null

    fun syncModeFromPrefs() {
        activeGameMode = Prefs.isGameMode(this)
        updateModeChip()
    }

    private fun updateOverlayFlags(focusable: Boolean, keepScreenOn: Boolean = isAgentRunning()) {
        val root = islandRoot ?: return
        val params = islandParams ?: return
        var nextFlags = WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
        if (!focusable) nextFlags = nextFlags or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
        if (keepScreenOn) nextFlags = nextFlags or WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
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
            panel.scaleX = 0.85f
            panel.scaleY = 0.85f
            panel.animate()
                .alpha(1f)
                .scaleX(1f)
                .scaleY(1f)
                .setDuration(200L)
                .setInterpolator(OvershootInterpolator(1.06f))
                .start()
            if (focusInput) {
                updateOverlayFlags(focusable = true)
                goalEt?.postDelayed({
                    goalEt?.requestFocus()
                    val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
                    goalEt?.let { imm.showSoftInput(it, InputMethodManager.SHOW_IMPLICIT) }
                }, 140L)
            }
        } else {
            updateOverlayFlags(focusable = false)
            panel.visibility = View.GONE
            pill.visibility = View.VISIBLE
            pill.scaleX = 0.88f
            pill.animate().scaleX(1f).setDuration(150L).setInterpolator(OvershootInterpolator(1.08f)).start()
        }
    }

    private fun updateModeChip() {
        modeChip?.apply {
            text = if (activeGameMode) "Game" else "App"
            setTextColor(Color.WHITE)
            background = GradientDrawable().apply {
                setColor(Color.parseColor(if (activeGameMode) "#6B5CE7" else "#4E8DF5"))
                cornerRadius = dp(999).toFloat()
            }
        }
    }

    /** Sleek Joyride SkydiveBubble-inspired obsidian pill tucked beneath the camera cutout. */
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
            // Crucial Joyride pattern: hide overlay completely from Accessibility node scanning!
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        }

        val pill = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(14), dp(7), dp(14), dp(7))
            elevation = dp(8).toFloat()
            background = GradientDrawable().apply {
                setColor(0xF5111114.toInt())
                cornerRadius = dp(999).toFloat()
                setStroke(1, 0x26FFFFFF)
            }
            setOnClickListener { setExpanded(true, focusInput = true) }
            TouchFeedback.attach(this, 0.94f)
        }

        val dot = View(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(8), dp(8)).apply { marginEnd = dp(8) }
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#4E8DF5"))
            }
        }
        statusDot = dot

        val pLabel = TextView(this).apply {
            text = "SkyDroid"
            setTextColor(Color.parseColor("#F3F4F6"))
            textSize = 12f
            isSingleLine = true
        }
        pillLabel = pLabel
        pill.addView(dot)
        pill.addView(pLabel)

        val drawer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            setPadding(dp(16), dp(14), dp(16), dp(14))
            elevation = dp(12).toFloat()
            background = GradientDrawable().apply {
                setColor(0xF5111114.toInt())
                cornerRadius = dp(28).toFloat()
                setStroke(1, 0x26FFFFFF)
            }
        }

        val topRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val title = TextView(this).apply {
            text = "SkyDroid"
            setTextColor(Color.parseColor("#F3F4F6"))
            textSize = 13f
            setPadding(0, 0, dp(8), 0)
        }

        val chip = TextView(this).apply {
            textSize = 11f
            setPadding(dp(10), dp(4), dp(10), dp(4))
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
            setTextColor(Color.parseColor("#8F96A3"))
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
            setTextColor(Color.parseColor("#8F96A3"))
            textSize = 17f
            setPadding(dp(8), 0, dp(6), 0)
            setOnClickListener { setExpanded(false) }
        }

        val closeBtn = TextView(this).apply {
            text = "✕"
            setTextColor(Color.parseColor("#8F96A3"))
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
            setPadding(0, dp(10), 0, 0)
        }

        val et = EditText(this).apply {
            hint = "Command…"
            setHintTextColor(Color.parseColor("#6D7482"))
            setTextColor(Color.parseColor("#F3F4F6"))
            textSize = 14f
            isSingleLine = true
            imeOptions = EditorInfo.IME_ACTION_SEND
            setPadding(dp(16), dp(10), dp(16), dp(10))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#262A34"))
                cornerRadius = dp(999).toFloat()
            }
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = dp(8)
            }
            setOnClickListener {
                updateOverlayFlags(focusable = true)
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
            setTextColor(Color.WHITE)
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#4E8DF5"))
                cornerRadius = dp(999).toFloat()
            }
            minWidth = dp(60)
            minimumHeight = dp(40)
            stateListAnimator = null
            setPadding(dp(14), dp(4), dp(14), dp(4))
            setOnClickListener {
                if (isAgentRunning()) {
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
            setFitInsetsTypes(0)
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            setTitle("SkyDroid bar")
        }

        wm.addView(root, params)
        islandRoot = root
        islandParams = params
        collapsedPill = pill
        expandedPanel = drawer

        updateLiveNotification("Ready · tap Command to run", running = false)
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
        ChatStore.add(ChatRole.USER_ISLAND, goal, tag = "Quick Bar")
        startAgent(goal, fromIsland = true, goHomeIfInSelf = false)
    }

    fun hideOverlay() {
        islandRoot?.let { runCatching { wm.removeViewImmediate(it) } }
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
        updateLiveNotification("Ready", running = false)
    }

    private fun setStatus(msg: String, running: Boolean? = null, isError: Boolean = false) {
        scope.launch {
            pillLabel?.text = msg
            drawerStatus?.text = msg
            (statusDot?.background as? GradientDrawable)?.setColor(
                Color.parseColor(
                    when {
                        isError -> "#FF6B6B"
                        running == true -> if (activeGameMode) "#8E82FF" else "#34C77B"
                        else -> "#4E8DF5"
                    }
                )
            )
            if (running != null) {
                actionBtn?.text = if (running) "Stop" else "Go"
                (actionBtn?.background as? GradientDrawable)?.setColor(
                    Color.parseColor(if (running) "#FF6B6B" else "#4E8DF5")
                )
                actionBtn?.setTextColor(Color.WHITE)
                updateOverlayFlags(focusable = false, keepScreenOn = running)
            }
            updateLiveNotification(msg, running = running ?: isAgentRunning())
        }
    }

    fun stopAgent(reason: String = "Stopped") {
        val wasRunning = isAgentRunning()
        agentJob?.cancel()
        agentJob = null
        releaseWakeLock()
        annotator.reset()
        setStatus(reason, running = false)
        if (wasRunning) {
            ChatStore.add(ChatRole.SYSTEM, reason)
        }
    }

    /**
     * Modeled on fundotinc/joyride's SkydiveWindows.target():
     * Scans interactive windows on default display and STRICTLY skips SkyDroid itself,
     * SystemUI overlays, permission dialogs, and package installers.
     */
    private fun resolveExternalTarget(): ExternalTarget? {
        val allWindows = try {
            windows
        } catch (_: Throwable) {
            emptyList()
        }
        // Prefer focused external application window first, then active, then highest-layer app window.
        val sorted = allWindows
            .filter { it.displayId == Display.DEFAULT_DISPLAY && it.type == AccessibilityWindowInfo.TYPE_APPLICATION }
            .sortedWith(
                compareByDescending<AccessibilityWindowInfo> { it.isFocused }
                    .thenByDescending { it.isActive }
                    .thenByDescending { it.layer }
            )
        for (w in sorted) {
            val root = runCatching { w.root }.getOrNull() ?: continue
            val pkg = root.packageName?.toString()
            if (TargetPolicy.isAllowedTargetPackage(pkg, packageName)) {
                return ExternalTarget(w.id, pkg!!, root)
            }
        }
        // Safe fallback to rootInActiveWindow ONLY if it is NOT SkyDroid itself
        val fallback = runCatching { rootInActiveWindow }.getOrNull() ?: return null
        val pkg = fallback.packageName?.toString()
        if (TargetPolicy.isAllowedTargetPackage(pkg, packageName)) {
            return ExternalTarget(fallback.windowId, pkg!!, fallback)
        }
        return null
    }

    private fun isSelfForeground(): Boolean {
        val activePkg = runCatching { rootInActiveWindow?.packageName?.toString() }.getOrNull()
        return activePkg == packageName
    }

    private var wakeLock: PowerManager.WakeLock? = null
    private var screenshotGapMs = 900L

    private fun acquireWakeLock() {
        runCatching {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            if (wakeLock == null) {
                wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "SkyDroid::AgentLoop").apply {
                    setReferenceCounted(false)
                }
            }
            wakeLock?.acquire(10 * 60 * 1000L)
        }
    }

    private fun releaseWakeLock() {
        runCatching {
            if (wakeLock?.isHeld == true) wakeLock?.release()
        }
    }

    fun startAgent(goal: String, fromIsland: Boolean = false, goHomeIfInSelf: Boolean = true) {
        showOverlay(startExpanded = false)
        updateOverlayFlags(focusable = false, keepScreenOn = true)
        acquireWakeLock()
        agentJob?.cancel()
        annotator.reset()
        screenshotGapMs = 900L

        if (!fromIsland) {
            ChatStore.add(ChatRole.USER_APP, goal, tag = if (activeGameMode) "Game" else "App")
        }

        val provider = Prefs.getProvider(this)
        if (provider == ProviderType.OLLAMA && Prefs.getVpsUrl(this).isEmpty()) {
            ChatStore.add(ChatRole.ERROR, "No VPS URL set. Open Models to pick Kilo / Keyless Cloud / Phone AI, or enter your VPS URL.")
            releaseWakeLock()
            setStatus("Pick model", running = false, isError = true)
            return
        }
        if (provider == ProviderType.PHONE_LOCAL && !LocalPhoneEngine.isDownloaded(this, ProviderCatalog.findPhoneModel(Prefs.getPhoneModel(this)))) {
            ChatStore.add(ChatRole.ERROR, "Phone AI model not downloaded yet. Open Models → Phone Local AI → Download.")
            releaseWakeLock()
            setStatus("Download AI", running = false, isError = true)
            return
        }

        val activeLabel = aiClient.activeLabel(this)
        val modelHasVision = aiClient.supportsVision(this)
        val speed = Prefs.getSpeed(this)
        val maxSteps = Prefs.getMaxSteps(this)
        val isGame = activeGameMode
        val settleMs = Prefs.settleDelayMs(speed, isGame)
        val maxSide = if (isGame) 360 else 512
        val capQ = if (isGame) 45 else 58

        ChatStore.add(ChatRole.SYSTEM, "Using $activeLabel")
        if (isGame && !modelHasVision) {
            ChatStore.add(ChatRole.SYSTEM, "Tip: $activeLabel is text-only; pick LLM7 Gemma 4 31B or Qwen3-VL for games.")
        }

        setStatus("Starting…", running = true)
        agentJob = scope.launch {
            try {
                // Joyride startup pattern: if launched from inside SkyDroid itself, go Home first
                // so the AI NEVER reads or taps SkyDroid's own UI on Step 1!
                if (goHomeIfInSelf && isSelfForeground()) {
                    performGlobalAction(GLOBAL_ACTION_HOME)
                    var waited = 0
                    while (isActive && isSelfForeground() && waited < 1400) {
                        delay(120)
                        waited += 120
                    }
                }

                val history = mutableListOf<String>()
                var lastSig = ""
                var repeats = 0
                var step = 0
                var capFailures = 0
                var consecutiveErrors = 0
                var badFormatHint = ""

                while (isActive && (maxSteps == 0 || step < maxSteps)) {
                    // Keep Vivo OriginOS / Android Doze from killing long-running sessions.
                    acquireWakeLock()
                    refreshScreenSize()

                    // Never target or screenshot SkyDroid itself while the user glances at Chat.
                    val target = resolveExternalTarget()
                    if (target == null && isSelfForeground()) {
                        setStatus("Waiting…", running = true)
                        delay(450)
                        continue
                    }

                    step++
                    val activePkg = target?.pkg.orEmpty()
                    val (uiHints, uiCount) = if (isGame || target == null) {
                        "" to 0
                    } else {
                        collectUiHints(target.root, limit = 24)
                    }

                    // Never send images to a text-only model; otherwise hybrid Fast-UI vs Vision.
                    val useVision = modelHasVision && (isGame || uiCount < 3 || repeats >= 2)
                    var jpg: ByteArray? = null
                    var capMs = 0L

                    if (useVision) {
                        val tCap = System.currentTimeMillis()
                        val (bytes, errMsg) = captureAnnotatedAiJpeg(maxSide, capQ, isGame)
                        capMs = System.currentTimeMillis() - tCap
                        if (bytes == null) {
                            capFailures++
                            if (errMsg == "Rate limit") {
                                screenshotGapMs = (screenshotGapMs + 350L).coerceAtMost(2600L)
                            }
                            if (capFailures == 1 || capFailures % 3 == 0) {
                                ChatStore.add(ChatRole.ERROR, "Capture retry ($capFailures): $errMsg")
                            }
                            setStatus("Cap retry $capFailures", isError = true)
                            if (!isGame && capFailures >= 10) {
                                setStatus("Cap paused", running = false, isError = true)
                                ChatStore.add(ChatRole.SYSTEM, "Paused after 10 capture failures ($errMsg).")
                                return@launch
                            }
                            delay(if (errMsg == "Rate limit") 900L else 600L)
                            continue
                        }
                        capFailures = 0
                        jpg = bytes
                    }

                    val lastSummary = history.lastOrNull().orEmpty()
                    val note = when {
                        badFormatHint.isNotEmpty() -> badFormatHint
                        !isGame && lastSummary.startsWith("already_open") ->
                            "ALREADY inside $activePkg. Do NOT use open; tap the matching UI element."
                        !isGame && lastSummary.contains("FAIL") ->
                            "Previous action failed ($lastSummary). Try another coordinate, swipe, or back."
                        !isGame && repeats >= 2 ->
                            "STUCK: previous action repeated $repeats times. Pick a different UI element, swipe, or back."
                        else -> ""
                    }
                    badFormatHint = ""

                    val modeTag = if (useVision) "Vision" else "Fast UI"
                    setStatus(if (maxSteps == 0) "#$step · $modeTag" else "$step/$maxSteps · $modeTag")

                    val batch = try {
                        withContext(Dispatchers.IO) {
                            aiClient.nextActions(this@SkyDroidAccessibilityService, isGame, goal, jpg, history, uiHints, note, activePkg)
                        }
                    } catch (ce: kotlinx.coroutines.CancellationException) {
                        throw ce
                    } catch (e: Exception) {
                        consecutiveErrors++
                        val err = e.message ?: "Request failed"
                        if (err.startsWith("Non-JSON") || err.startsWith("Empty model")) {
                            badFormatHint = "Reply ONLY with one valid JSON object like {\"action\":\"tap\",\"x\":500,\"y\":500}."
                        }
                        ChatStore.add(ChatRole.ERROR, "Step #$step retry ($consecutiveErrors): $err")
                        setStatus("Retry #$consecutiveErrors", running = true, isError = true)
                        if (!isGame && consecutiveErrors >= 8) {
                            ChatStore.add(ChatRole.SYSTEM, "Paused after 8 consecutive errors.")
                            setStatus("Paused · error", running = false, isError = true)
                            return@launch
                        }
                        delay(if (consecutiveErrors < 3) 700L else 1800L)
                        continue
                    }

                    consecutiveErrors = 0
                    if (!isActive) break
                    val firstAct = batch.actions.first()
                    val llmMs = batch.latencyMs

                    if (!isGame && batch.actions.size == 1 && firstAct.action == "done" &&
                        (lastSummary.contains("FAIL") || lastSummary.startsWith("open_BLOCKED") || lastSummary == "no_input_focus")
                    ) {
                        badFormatHint = "Task not done yet because $lastSummary. Fix it first."
                        ChatStore.add(ChatRole.SYSTEM, "Ignored premature done after $lastSummary — retrying.")
                        delay(settleMs)
                        continue
                    }

                    val sig = batch.actions.joinToString("|") { "${it.action}:${it.x.toInt()}:${it.y.toInt()}:${it.text}:${it.key}:${it.app}" }
                    if (sig == lastSig) repeats++ else { lastSig = sig; repeats = 0 }

                    val summaries = mutableListOf<String>()
                    var doneNote: String? = null
                    for ((idx, act) in batch.actions.withIndex()) {
                        if (!isActive) break
                        val s = executeAction(act, activePkg, target?.root)
                        summaries.add(s)
                        history.add(s)
                        if (!isGame && act.action == "done") {
                            doneNote = act.note.ifBlank { "Task completed." }
                            break
                        }
                        if (idx < batch.actions.lastIndex) delay(24L)
                    }

                    val summaryText = summaries.joinToString(" → ")
                    setStatus("#$step · ${llmMs}ms", running = true)
                    val extra = if (jpg != null) " · cap ${capMs}ms · ${jpg.size / 1024}KB" else ""
                    val appShort = activePkg.substringAfterLast('.').ifEmpty { "home" }
                    val burstTag = if (batch.actions.size > 1) " · x${batch.actions.size}" else ""
                    ChatStore.add(
                        ChatRole.ACTION,
                        "$summaryText\n${batch.raw}",
                        latencyMs = llmMs,
                        tag = "#$step · $modeTag$burstTag · ${batch.modelUsed} · $appShort$extra"
                    )

                    if (doneNote != null) {
                        ChatStore.add(ChatRole.AI, doneNote, latencyMs = llmMs, tag = "Done")
                        setStatus("Done · ${llmMs}ms", running = false)
                        return@launch
                    }
                    if (!isGame && repeats >= 12) {
                        ChatStore.add(ChatRole.SYSTEM, "Paused: same action repeated 12x with no progress.")
                        setStatus("Stuck · paused", running = false)
                        return@launch
                    }
                    delay(settleMs)
                }
                ChatStore.add(ChatRole.SYSTEM, "Completed $step steps.")
                setStatus("Done ($step)", running = false)
            } catch (_: kotlinx.coroutines.CancellationException) {
                // Cancelled cleanly
            } finally {
                releaseWakeLock()
            }
        }
    }

    private fun collectUiHints(root: AccessibilityNodeInfo, limit: Int = 24): Pair<String, Int> {
        val out = mutableListOf<String>()
        val rect = Rect()
        val q = ArrayDeque<AccessibilityNodeInfo>()
        q.add(root)
        var visited = 0
        while (q.isNotEmpty() && out.size < limit && visited < 220) {
            val node = q.removeFirst()
            visited++
            val rawText = node.text?.toString()?.trim().orEmpty()
            val rawDesc = node.contentDescription?.toString()?.trim().orEmpty()
            val label = rawText.ifEmpty { rawDesc }
            val interactive = node.isClickable || node.isEditable || node.isCheckable
            if (label.isNotEmpty() && label.length <= 32 && interactive && !node.isPassword) {
                node.getBoundsInScreen(rect)
                if (rect.width() > 8 && rect.height() > 8 && rect.centerX() in 0..screenW && rect.centerY() in 0..screenH) {
                    val nx = (rect.centerX() * 1000 / screenW.coerceAtLeast(1))
                    val ny = (rect.centerY() * 1000 / screenH.coerceAtLeast(1))
                    val kind = when {
                        node.isEditable -> "[input]"
                        node.isCheckable -> if (node.isChecked) "[on]" else "[off]"
                        else -> ""
                    }
                    out.add("$label$kind@($nx,$ny)")
                }
            }
            for (i in 0 until node.childCount) {
                node.getChild(i)?.let { q.add(it) }
            }
        }
        return out.joinToString(", ") to out.size
    }

    private suspend fun captureAnnotatedAiJpeg(
        maxSide: Int,
        quality: Int,
        gameMode: Boolean
    ): Pair<ByteArray?, String> {
        val elapsed = System.currentTimeMillis() - lastScreenshotAt
        if (elapsed < screenshotGapMs) {
            delay(screenshotGapMs - elapsed)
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

    private suspend fun executeAction(
        act: AgentAction,
        activePkg: String,
        targetRoot: AccessibilityNodeInfo?
    ): String = when (act.action) {
        "tap" -> {
            annotator.recordTap(act.x, act.y)
            val ok = dispatchTap(act.x / 1000f * screenW, act.y / 1000f * screenH, 32L)
            if (ok) "tap(${act.x.toInt()},${act.y.toInt()})" else "tap_FAIL"
        }
        "double_tap" -> {
            annotator.recordTap(act.x, act.y)
            val px = act.x / 1000f * screenW
            val py = act.y / 1000f * screenH
            dispatchTap(px, py, 28L)
            delay(55)
            dispatchTap(px, py, 28L)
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
            if (typeTextIntoFocused(act.text, targetRoot)) "type(${act.text.take(14)})" else "no_input_focus"
        }
        "key" -> {
            val k = act.key.lowercase().trim()
            annotator.recordKey(k)
            pressVirtualKey(k, act.ms.coerceIn(120L, 1500L), targetRoot)
            "key($k)"
        }
        "open" -> {
            val targetPkg = resolveAppPackage(act.app)
            when {
                targetPkg == null || targetPkg == packageName -> "open_BLOCKED(${act.app})"
                targetPkg == activePkg -> "already_open(${act.app})"
                launchPackage(targetPkg) -> {
                    delay(650)
                    "open(${act.app})"
                }
                else -> "open_FAIL(${act.app})"
            }
        }
        "wait" -> {
            delay(act.ms)
            "wait ${act.ms}ms"
        }
        "done" -> "done"
        else -> "noop(${act.action})"
    }

    /** Joyride SkydiveGesture pattern: explicit mainHandler + RuntimeException guard. */
    private suspend fun dispatchGestureSafe(gesture: GestureDescription): Boolean =
        suspendCancellableCoroutine { cont ->
            val callback = object : GestureResultCallback() {
                override fun onCompleted(g: GestureDescription?) {
                    if (cont.isActive) cont.resume(true)
                }
                override fun onCancelled(g: GestureDescription?) {
                    if (cont.isActive) cont.resume(false)
                }
            }
            val accepted = try {
                dispatchGesture(gesture, callback, mainHandler)
            } catch (_: RuntimeException) {
                false
            }
            if (!accepted && cont.isActive) cont.resume(false)
        }

    private suspend fun dispatchTap(x: Float, y: Float, durationMs: Long): Boolean {
        val sx = x.coerceIn(1f, (screenW - 2).toFloat())
        val sy = y.coerceIn(1f, (screenH - 2).toFloat())
        val p = Path().apply {
            moveTo(sx, sy)
            lineTo(sx + 0.5f, sy + 0.5f)
        }
        val stroke = GestureDescription.StrokeDescription(p, 0L, durationMs)
        return dispatchGestureSafe(GestureDescription.Builder().addStroke(stroke).build())
    }

    private suspend fun dispatchSwipe(x1: Float, y1: Float, x2: Float, y2: Float, durationMs: Long): Boolean {
        val p = Path().apply {
            moveTo(x1.coerceIn(1f, (screenW - 2).toFloat()), y1.coerceIn(1f, (screenH - 2).toFloat()))
            lineTo(x2.coerceIn(1f, (screenW - 2).toFloat()), y2.coerceIn(1f, (screenH - 2).toFloat()))
        }
        val stroke = GestureDescription.StrokeDescription(p, 0L, durationMs)
        return dispatchGestureSafe(GestureDescription.Builder().addStroke(stroke).build())
    }

    private suspend fun dispatchDualTouch(
        x1: Float, y1: Float, x2: Float, y2: Float, durationMs: Long
    ): Boolean {
        val p1 = Path().apply { moveTo(x1, y1); lineTo(x1 + 0.5f, y1 + 0.5f) }
        val p2 = Path().apply { moveTo(x2, y2); lineTo(x2 + 0.5f, y2 + 0.5f) }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(p1, 0L, durationMs))
            .addStroke(GestureDescription.StrokeDescription(p2, 0L, durationMs))
            .build()
        return dispatchGestureSafe(gesture)
    }

    private fun isSensitiveInput(type: Int): Boolean =
        when (type and (InputType.TYPE_MASK_CLASS or InputType.TYPE_MASK_VARIATION)) {
            0x81, 0x91, 0xe1, 0x12 -> true // password / visible / web / numeric password
            else -> false
        }

    private fun findEditableNode(targetRoot: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
        val root = targetRoot ?: resolveExternalTarget()?.root ?: return null
        if (root.packageName?.toString() == packageName) return null
        val focused = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
        if (focused != null && focused.refresh() && focused.isEditable &&
            focused.isEnabled && !focused.isPassword && !isSensitiveInput(focused.inputType)
        ) {
            return focused
        }
        val q = ArrayDeque<AccessibilityNodeInfo>()
        q.add(root)
        while (q.isNotEmpty()) {
            val node = q.removeFirst()
            if (node.isEditable && node.isVisibleToUser && node.isEnabled &&
                !node.isPassword && !isSensitiveInput(node.inputType)
            ) {
                return node
            }
            for (i in 0 until node.childCount) node.getChild(i)?.let { q.add(it) }
        }
        return null
    }

    private fun typeTextIntoFocused(text: String, targetRoot: AccessibilityNodeInfo?): Boolean {
        val node = findEditableNode(targetRoot) ?: return false
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        }
        if (node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) return true
        val cb = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cb.setPrimaryClip(ClipData.newPlainText("SkyDroid", text))
        return node.performAction(AccessibilityNodeInfo.ACTION_PASTE)
    }

    private suspend fun pressVirtualKey(key: String, holdMs: Long, targetRoot: AccessibilityNodeInfo?) {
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
            "enter", "return" -> findEditableNode(targetRoot)?.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
            "backspace" -> {
                val node = findEditableNode(targetRoot) ?: return
                val cur = node.text?.toString().orEmpty()
                if (cur.isNotEmpty()) {
                    node.performAction(
                        AccessibilityNodeInfo.ACTION_SET_TEXT,
                        Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, cur.dropLast(1)) }
                    )
                }
            }
            "space" -> {
                val node = findEditableNode(targetRoot) ?: return
                val cur = node.text?.toString().orEmpty()
                node.performAction(
                    AccessibilityNodeInfo.ACTION_SET_TEXT,
                    Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, "$cur ") }
                )
            }
        }
    }

    private fun resolveAppPackage(name: String): String? {
        val pm = packageManager
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val installed = runCatching {
            pm.queryIntentActivities(intent, 0).map {
                it.loadLabel(pm).toString() to it.activityInfo.packageName
            }
        }.getOrDefault(emptyList())
        return TargetPolicy.matchInstalledPackage(name, installed, packageName)
    }

    private fun launchPackage(pkg: String): Boolean {
        if (pkg == packageName) return false
        val launch = packageManager.getLaunchIntentForPackage(pkg) ?: return false
        launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return runCatching {
            startActivity(launch)
            true
        }.getOrDefault(false)
    }
}
