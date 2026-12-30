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

        val MENU_PLAY_LABELS: Set<String> = setOf("play", "join", "start")
        private val INTERACTIVE_ACTIONS: Set<String> = setOf(
            "tap", "double_tap", "rapid_tap", "long_press", "hold", "swipe", "dual", "key", "move", "move_jump"
        )

        /** Matches concise menu launch button labels such as "Play", "JOIN", or "Start" (never "Play Store"). */
        fun isMenuPlayLabel(raw: CharSequence?): Boolean {
            if (raw == null) return false
            val norm = raw.toString().trim().replace(Regex("\\s+"), " ").lowercase()
            return norm in MENU_PLAY_LABELS
        }

        /** Maps cardinal/diagonal movement strings (WASD, arrows, forward/back, combos) to unit (dx, dy). */
        fun parseMoveVector(rawDir: String): Pair<Float, Float>? {
            val d = 0.70710677f
            return when (rawDir.trim().lowercase().replace('-', '_').replace(' ', '_')) {
                "w", "up", "forward", "fwd", "north" -> 0f to -1f
                "s", "down", "back", "backward", "south" -> 0f to 1f
                "a", "left", "west" -> -1f to 0f
                "d", "right", "east" -> 1f to 0f
                "w+a", "a+w", "wa", "up_left", "upleft", "nw", "forward_left" -> -d to -d
                "w+d", "d+w", "wd", "up_right", "upright", "ne", "forward_right" -> d to -d
                "s+a", "a+s", "sa", "down_left", "downleft", "sw", "back_left" -> -d to d
                "s+d", "d+s", "sd", "down_right", "downright", "se", "back_right" -> d to d
                else -> null
            }
        }

        /** Detects when a Game Mode swipe starts on the left virtual thumbstick zone so we push-and-hold properly. */
        fun isStickDragInGame(nx1: Float, ny1: Float, nx2: Float, ny2: Float): Boolean {
            if (nx1 !in 20f..400f || ny1 !in 460f..980f) return false
            val dist = kotlin.math.hypot((nx2 - nx1).toDouble(), (ny2 - ny1).toDouble())
            return dist in 18.0..480.0
        }

        /** Top 6% status bar strip where double-tap triggers screen-off on Vivo OriginOS / Android. */
        fun isStatusBarZone(py: Float, screenH: Int): Boolean =
            screenH > 0 && py < (screenH * 0.06f)

        /** Matches Android home launchers where double-tapping empty wallpaper turns the screen off. */
        fun isLauncherPackage(pkg: String): Boolean {
            val l = pkg.lowercase()
            return l.contains("launcher") ||
                l.contains("miui.home") ||
                l.contains("trebuchet") ||
                l.contains("nexuslauncher")
        }

        /**
         * Prevents blind text-only models and unsafe screen zones from firing double-tap-to-sleep!
         */
        fun shouldGuardDoubleTap(
            modelHasVision: Boolean,
            pkg: String,
            py: Float,
            screenH: Int,
            hasClickableNode: Boolean
        ): Boolean {
            if (!modelHasVision) return true
            if (isStatusBarZone(py, screenH)) return true
            if (isLauncherPackage(pkg) && !hasClickableNode) return true
            return false
        }
    }

    private data class ExternalTarget(
        val windowId: Int,
        val pkg: String,
        val root: AccessibilityNodeInfo
    )

    private data class CaptureResult(
        val jpeg: ByteArray?,
        val error: String,
        val sample: IntArray = IntArray(0),
        val reflexTarget: Pair<Float, Float>? = null
    )

    private val mainHandler = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val aiClient = AiClient()
    private val annotator = AiFrameAnnotator()

    private lateinit var wm: WindowManager
    private lateinit var nm: NotificationManager

    // Cute draggable M3 Expressive circular Buddy
    private var buddyRoot: LinearLayout? = null
    private var buddyParams: WindowManager.LayoutParams? = null
    private var buddyView: SkyDroidBuddyView? = null
    private var expandedPanel: LinearLayout? = null
    private var drawerStatus: TextView? = null
    private var modeChip: TextView? = null
    private var cursorChip: TextView? = null
    private var goalEt: EditText? = null
    private var actionBtn: Button? = null
    private var buddyOnRight = true

    // Demo Pad touch-capture overlay for learning user taps/swipes
    private var demoOverlay: View? = null
    private var demoParams: WindowManager.LayoutParams? = null
    private var demoPillView: TextView? = null
    private var macroJob: Job? = null
    private var lastDemoStepAt = 0L

    // Non-touchable animated M3 Expressive virtual mouse pointer
    private var cursorView: SkyDroidCursorView? = null
    private var cursorParams: WindowManager.LayoutParams? = null
    private var cursorShown = false
    private var cursorCurX = 540f
    private var cursorCurY = 1200f
    private var cursorAnim: android.animation.ValueAnimator? = null
    private var buddyMoveAnim: android.animation.ValueAnimator? = null
    private var buddyReturnJob: Job? = null

    private var agentJob: Job? = null
    @Volatile
    private var agentRunId = 0L
    private val wakeLockLock = Any()
    private var screenW = 1080
    private var screenH = 2400
    private var lastFrameW = 0
    private var lastFrameH = 0
    private var activeGameMode = false
    private var activeGameProfile: GameProfile? = null
    private var activeBoxes: List<ScreenBox> = emptyList()
    private var activeSubBoxes: List<ScreenBox> = emptyList()
    private var lastDeviceProfile = ""
    private var lastShellOutput = ""
    private var lastWebGuideNote = ""
    private var lastTapPx = -1000f
    private var lastTapPy = -1000f
    private data class KeyResult(val ok: Boolean, val label: String)

    private var sameTapStreak = 0
    private var lastTapNoChange = false
    private var stickNoChangeStreak = 0
    private var lastActionWasStickMove = false
    private var currentModelHasVision = true
    private var lastActionBadge = ""
    private var isExpanded = false
    private var lastScreenshotAt = 0L

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        ChatStore.init(this)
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
        stopDemoRecording()
        macroJob?.cancel()
        macroJob = null
        hideOverlay()
        if (::nm.isInitialized) {
            runCatching { nm.cancel(NOTIF_ID) }
        }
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
        if (!::nm.isInitialized) return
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
                .setContentTitle(if (running) "SkyDroid running" else "SkyDroid Buddy")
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
        if (!::wm.isInitialized) return
        runCatching {
            val bounds = wm.maximumWindowMetrics.bounds
            screenW = bounds.width().coerceAtLeast(1)
            screenH = bounds.height().coerceAtLeast(1)
        }
    }

    private fun dp(v: Int): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), resources.displayMetrics).toInt()

    fun isOverlayShowing(): Boolean = buddyRoot != null

    fun syncModeFromPrefs() {
        activeGameMode = Prefs.isGameMode(this)
        updateModeChip()
        if (isAgentRunning()) setBuddyMood(if (activeGameMode) BuddyMood.GAME else BuddyMood.ACTING)
    }

    fun syncCursorFromPrefs() {
        scope.launch {
            if (Prefs.showAiCursor(this@SkyDroidAccessibilityService) && isOverlayShowing()) {
                ensureCursorOverlay()
                cursorView?.visibility = if (isAgentRunning()) View.VISIBLE else View.GONE
            } else {
                removeCursorOverlay()
            }
            updateCursorChip()
        }
    }

    private fun setBuddyMood(mood: BuddyMood) {
        scope.launch {
            buddyView?.mood = mood
        }
    }

    private fun ensureCursorOverlay() {
        if (!::wm.isInitialized) return
        if (!Prefs.showAiCursor(this)) return
        if (cursorView != null) return
        val size = dp(44)
        val cv = SkyDroidCursorView(this).apply {
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            visibility = View.GONE
        }
        val params = WindowManager.LayoutParams(
            size,
            size,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = screenW / 2 - (size * 0.28f).toInt()
            y = screenH / 2 - (size * 0.28f).toInt()
            setFitInsetsTypes(0)
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            setTitle("SkyDroid cursor")
        }
        runCatching {
            wm.addView(cv, params)
            cursorView = cv
            cursorParams = params
            cursorShown = true
        }
    }

    private fun removeCursorOverlay() {
        cursorAnim?.cancel()
        cursorAnim = null
        cursorView?.let { if (::wm.isInitialized) runCatching { wm.removeViewImmediate(it) } }
        cursorView = null
        cursorParams = null
        cursorShown = false
    }

    /** Smoothly glides the M3 cursor arrow to (px, py) at 60fps and fires a press-dip ripple on arrival. */
    private suspend fun moveVirtualCursor(px: Float, py: Float, ripple: Boolean, waitGlide: Boolean = false) {
        if (!Prefs.showAiCursor(this)) return
        val startX = cursorCurX
        val startY = cursorCurY
        cursorCurX = px
        cursorCurY = py
        val dur = if (activeGameMode) 95L else 150L
        val dist = kotlin.math.hypot((px - startX).toDouble(), (py - startY).toDouble())
        ensureCursorOverlay()
        val cv = cursorView ?: return
        val cp = cursorParams ?: return
        val size = dp(44)
        val tipOff = (size * 0.28f).toInt()
        cv.visibility = View.VISIBLE
        cursorAnim?.cancel()
        if (dist < 10.0) {
            cp.x = (px.toInt() - tipOff).coerceIn(-tipOff, screenW - tipOff)
            cp.y = (py.toInt() - tipOff).coerceIn(-tipOff, screenH - tipOff)
            if (cv.isAttachedToWindow) runCatching { wm.updateViewLayout(cv, cp) }
            if (ripple) cv.triggerClickRipple(activeGameMode)
            return
        }
        val anim = android.animation.ValueAnimator.ofFloat(0f, 1f).apply {
            duration = dur
            interpolator = android.view.animation.DecelerateInterpolator()
            addUpdateListener {
                if (!cv.isAttachedToWindow) return@addUpdateListener
                val f = it.animatedValue as Float
                val ix = startX + (px - startX) * f
                val iy = startY + (py - startY) * f
                cp.x = (ix.toInt() - tipOff).coerceIn(-tipOff, screenW - tipOff)
                cp.y = (iy.toInt() - tipOff).coerceIn(-tipOff, screenH - tipOff)
                runCatching { wm.updateViewLayout(cv, cp) }
            }
            if (ripple) {
                addListener(object : android.animation.AnimatorListenerAdapter() {
                    private var cancelled = false
                    override fun onAnimationCancel(animation: android.animation.Animator) {
                        cancelled = true
                    }
                    override fun onAnimationEnd(animation: android.animation.Animator) {
                        if (!cancelled && cv.isAttachedToWindow) {
                            cv.triggerClickRipple(activeGameMode)
                        }
                    }
                })
            }
        }
        cursorAnim = anim
        anim.start()
        if (waitGlide) delay(dur.coerceAtMost(120L))
    }

    /** Temporarily passes all touches straight through Buddy so Interactive Buddy Touch never steals its own tap! */
    private fun setBuddyPassThrough(passThrough: Boolean) {
        if (!::wm.isInitialized) return
        val root = buddyRoot ?: return
        val params = buddyParams ?: return
        if (!root.isAttachedToWindow) return
        val next = if (passThrough) {
            params.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        } else {
            params.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
        }
        if (next != params.flags) {
            params.flags = next
            runCatching { wm.updateViewLayout(root, params) }
        }
    }

    /** Interactive Buddy Touch: flies the cute circular Buddy directly to (px, py) to boop the button! */
    private suspend fun buddyGlideAndBoop(px: Float, py: Float) {
        if (!Prefs.buddyInteractiveTouch(this) || isExpanded) return
        val root = buddyRoot ?: return
        val params = buddyParams ?: return
        val bv = buddyView ?: return
        if (!root.isAttachedToWindow) return
        buddyReturnJob?.cancel()
        val buddySize = dp(60)
        val half = buddySize / 2
        val targetX = (px.toInt() - half).coerceIn(0, (screenW - buddySize).coerceAtLeast(0))
        val targetY = (py.toInt() - half).coerceIn(dp(24), (screenH - buddySize - dp(24)).coerceAtLeast(dp(24)))
        val fromX = params.x
        val fromY = params.y
        params.gravity = Gravity.TOP or Gravity.START
        setBuddyPassThrough(true)
        buddyMoveAnim?.cancel()
        val dur = if (activeGameMode) 110L else 190L
        val anim = android.animation.ValueAnimator.ofFloat(0f, 1f).apply {
            duration = dur
            interpolator = OvershootInterpolator(1.1f)
            addUpdateListener {
                if (!root.isAttachedToWindow || buddyRoot !== root) return@addUpdateListener
                val f = it.animatedValue as Float
                params.x = (fromX + (targetX - fromX) * f).toInt()
                params.y = (fromY + (targetY - fromY) * f).toInt()
                runCatching { wm.updateViewLayout(root, params) }
            }
        }
        buddyMoveAnim = anim
        anim.start()
        delay(dur + 8L)
        if (!bv.isAttachedToWindow || buddyView !== bv) return
        // Cute squish boop right as tap fires underneath!
        bv.animate().scaleX(1.22f).scaleY(0.80f).setDuration(75L)
            .withEndAction {
                if (bv.isAttachedToWindow && buddyView === bv) {
                    bv.animate().scaleX(1f).scaleY(1f).setDuration(140L).setInterpolator(OvershootInterpolator(1.6f)).start()
                }
            }.start()
        // Hop back gently to edge after idle
        buddyReturnJob = scope.launch {
            delay(1600L)
            if (buddyRoot !== root || buddyParams !== params) return@launch
            setBuddyPassThrough(false)
            if (!isExpanded) snapBuddyToEdge(params.y)
        }
    }

    private fun updateOverlayFlags(focusable: Boolean, keepScreenOn: Boolean = isAgentRunning()) {
        if (!::wm.isInitialized) return
        val root = buddyRoot ?: return
        val params = buddyParams ?: return
        if (!root.isAttachedToWindow) return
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
                et.windowToken?.let { tok ->
                    val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
                    imm.hideSoftInputFromWindow(tok, 0)
                }
            }
        }
    }

    private fun setExpanded(expand: Boolean, focusInput: Boolean = false) {
        isExpanded = expand
        val panel = expandedPanel ?: return
        val root = buddyRoot ?: return
        val params = buddyParams ?: return
        val bv = buddyView ?: return
        if (expand) {
            params.gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            params.x = 0
            params.y = dp(90)
            if (root.isAttachedToWindow) runCatching { wm.updateViewLayout(root, params) }
            panel.visibility = View.VISIBLE
            panel.alpha = 0f
            panel.scaleX = 0.85f
            panel.scaleY = 0.85f
            panel.animate()
                .alpha(1f)
                .scaleX(1f)
                .scaleY(1f)
                .setDuration(200L)
                .setInterpolator(OvershootInterpolator(1.08f))
                .start()
            if (focusInput) {
                updateOverlayFlags(focusable = true)
                goalEt?.postDelayed({
                    val et = goalEt ?: return@postDelayed
                    if (!isExpanded || !et.isAttachedToWindow) return@postDelayed
                    et.requestFocus()
                    val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
                    imm.showSoftInput(et, InputMethodManager.SHOW_IMPLICIT)
                }, 140L)
            }
        } else {
            updateOverlayFlags(focusable = false)
            panel.animate().cancel()
            panel.visibility = View.GONE
            snapBuddyToEdge(params.y)
            bv.animate().scaleX(1.08f).scaleY(1.08f).setDuration(90L)
                .withEndAction { bv.animate().scaleX(1f).scaleY(1f).setDuration(120L).start() }.start()
        }
    }

    private fun snapBuddyToEdge(yPos: Int) {
        if (!::wm.isInitialized) return
        val root = buddyRoot ?: return
        val params = buddyParams ?: return
        if (!root.isAttachedToWindow) return
        refreshScreenSize()
        val buddySize = dp(60)
        params.gravity = Gravity.TOP or Gravity.START
        params.x = if (buddyOnRight) (screenW - buddySize - dp(8)) else dp(8)
        params.y = yPos.coerceIn(dp(64), (screenH - buddySize - dp(96)).coerceAtLeast(dp(64)))
        runCatching { wm.updateViewLayout(root, params) }
    }

    private fun updateModeChip() {
        modeChip?.apply {
            text = if (activeGameMode) "Game" else "App"
            setTextColor(Color.WHITE)
            background = GradientDrawable().apply {
                setColor(Color.parseColor(if (activeGameMode) "#7C6CF6" else "#4E8DF5"))
                cornerRadius = dp(999).toFloat()
            }
        }
    }

    private fun updateCursorChip() {
        cursorChip?.apply {
            val on = Prefs.showAiCursor(this@SkyDroidAccessibilityService)
            text = if (on) "Cursor: ON" else "Cursor: AI"
            setTextColor(Color.parseColor(if (on) "#B9F2D3" else "#8F96A3"))
            background = GradientDrawable().apply {
                setColor(Color.parseColor(if (on) "#132E20" else "#23272F"))
                cornerRadius = dp(999).toFloat()
            }
        }
    }

    /** Cute draggable Material 3 Expressive circular Buddy (replaces old top bar). */
    @android.annotation.SuppressLint("ClickableViewAccessibility")
    fun showOverlay(startExpanded: Boolean = false) {
        activeGameMode = Prefs.isGameMode(this)
        if (buddyRoot != null) {
            updateModeChip()
            updateCursorChip()
            ensureCursorOverlay()
            if (startExpanded) setExpanded(true, focusInput = true)
            return
        }
        refreshScreenSize()

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            // Crucial Joyride pattern: hide Buddy completely from Accessibility node scanning!
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        }

        val buddySize = dp(60)
        val bv = SkyDroidBuddyView(this).apply {
            mood = if (activeGameMode) BuddyMood.GAME else BuddyMood.IDLE
            layoutParams = LinearLayout.LayoutParams(buddySize, buddySize)
        }
        buddyView = bv

        val drawer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            setPadding(dp(16), dp(14), dp(16), dp(14))
            elevation = dp(14).toFloat()
            background = GradientDrawable().apply {
                setColor(0xF5111114.toInt())
                cornerRadius = dp(28).toFloat()
                setStroke(2, 0x33FFFFFF)
            }
        }

        val topRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val chip = TextView(this).apply {
            textSize = 11f
            setPadding(dp(10), dp(4), dp(10), dp(4))
            setOnClickListener {
                activeGameMode = !activeGameMode
                Prefs.setGameMode(this@SkyDroidAccessibilityService, activeGameMode)
                updateModeChip()
                bv.mood = if (activeGameMode) BuddyMood.GAME else BuddyMood.IDLE
                setStatus(if (activeGameMode) "Game mode" else "App mode")
            }
        }
        modeChip = chip

        val cChip = TextView(this).apply {
            textSize = 11f
            setPadding(dp(10), dp(4), dp(10), dp(4))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { marginStart = dp(6) }
            setOnClickListener {
                val next = !Prefs.showAiCursor(this@SkyDroidAccessibilityService)
                Prefs.setShowAiCursor(this@SkyDroidAccessibilityService, next)
                syncCursorFromPrefs()
            }
        }
        cursorChip = cChip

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

        topRow.addView(chip)
        topRow.addView(cChip)
        topRow.addView(dStatus)
        topRow.addView(collapseBtn)
        topRow.addView(closeBtn)

        val inputRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(10), 0, 0)
        }

        val et = EditText(this).apply {
            hint = "Tell Buddy what to play or do…"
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
                    if (!isExpanded || !isAttachedToWindow) return@postDelayed
                    val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
                    imm.showSoftInput(this, InputMethodManager.SHOW_IMPLICIT)
                }, 80L)
            }
            setOnEditorActionListener { _, actionId, _ ->
                if (actionId == EditorInfo.IME_ACTION_SEND || actionId == EditorInfo.IME_ACTION_GO || actionId == EditorInfo.IME_ACTION_DONE) {
                    submitFromBuddy()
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
                    submitFromBuddy()
                }
            }
        }
        actionBtn = btn
        updateModeChip()
        updateCursorChip()

        inputRow.addView(et)
        inputRow.addView(btn)
        drawer.addView(topRow)
        drawer.addView(inputRow)

        root.addView(bv)
        root.addView(
            drawer,
            LinearLayout.LayoutParams(
                (screenW * 0.92f).toInt().coerceAtLeast(dp(240)),
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(8)
            }
        )

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = screenW - buddySize - dp(8)
            y = dp(180)
            setFitInsetsTypes(0)
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            setTitle("SkyDroid buddy")
        }

        // Smooth drag + magnetic edge-snap + tap-to-expand + long-press-to-stop!
        var startRawX = 0f
        var startRawY = 0f
        var startWinX = 0
        var startWinY = 0
        var dragging = false
        bv.setOnTouchListener { v, ev ->
            when (ev.actionMasked) {
                android.view.MotionEvent.ACTION_DOWN -> {
                    startRawX = ev.rawX
                    startRawY = ev.rawY
                    startWinX = params.x
                    startWinY = params.y
                    dragging = false
                    v.animate().scaleX(0.90f).scaleY(0.90f).setDuration(80L).start()
                    true
                }
                android.view.MotionEvent.ACTION_MOVE -> {
                    val dx = (ev.rawX - startRawX).toInt()
                    val dy = (ev.rawY - startRawY).toInt()
                    if (!isExpanded && (kotlin.math.abs(dx) > dp(8) || kotlin.math.abs(dy) > dp(8))) {
                        dragging = true
                        if (root.isAttachedToWindow && buddyRoot === root) {
                            params.gravity = Gravity.TOP or Gravity.START
                            params.x = (startWinX + dx).coerceIn(0, (screenW - buddySize).coerceAtLeast(0))
                            params.y = (startWinY + dy).coerceIn(dp(36), (screenH - buddySize - dp(48)).coerceAtLeast(dp(36)))
                            runCatching { wm.updateViewLayout(root, params) }
                        }
                    }
                    true
                }
                android.view.MotionEvent.ACTION_UP, android.view.MotionEvent.ACTION_CANCEL -> {
                    v.animate().scaleX(1f).scaleY(1f).setDuration(140L).setInterpolator(OvershootInterpolator(1.6f)).start()
                    if (dragging) {
                        buddyOnRight = (params.x + buddySize / 2) >= (screenW / 2)
                        snapBuddyToEdge(params.y)
                    } else if (ev.actionMasked == android.view.MotionEvent.ACTION_UP) {
                        v.performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK)
                        setExpanded(!isExpanded, focusInput = !isExpanded)
                    }
                    true
                }
                else -> false
            }
        }

        try {
            wm.addView(root, params)
        } catch (e: Exception) {
            buddyView = null
            expandedPanel = null
            drawerStatus = null
            modeChip = null
            cursorChip = null
            goalEt = null
            actionBtn = null
            ChatStore.add(ChatRole.ERROR, "Overlay unavailable: ${e.message ?: "window error"}")
            return
        }
        buddyRoot = root
        buddyParams = params
        expandedPanel = drawer
        ensureCursorOverlay()

        updateLiveNotification("Buddy ready · tap Command", running = false)
        if (startExpanded) {
            setExpanded(true, focusInput = true)
        }
    }

    private fun submitFromBuddy() {
        val raw = goalEt?.text?.toString()?.trim().orEmpty()
        val goal = raw.ifEmpty { if (activeGameMode) "Play the game and keep progressing" else "" }
        if (goal.isEmpty()) {
            setStatus("Type a command")
            return
        }
        goalEt?.setText("")
        setExpanded(false)
        ChatStore.add(ChatRole.USER_ISLAND, goal, tag = "Buddy")
        startAgent(goal, fromIsland = true, goHomeIfInSelf = false)
    }

    fun hideOverlay() {
        buddyReturnJob?.cancel()
        buddyReturnJob = null
        buddyMoveAnim?.cancel()
        buddyMoveAnim = null
        buddyView?.animate()?.cancel()
        expandedPanel?.animate()?.cancel()
        setBuddyPassThrough(false)
        removeCursorOverlay()
        buddyRoot?.let { if (::wm.isInitialized) runCatching { wm.removeViewImmediate(it) } }
        buddyRoot = null
        buddyParams = null
        buddyView = null
        expandedPanel = null
        drawerStatus = null
        modeChip = null
        cursorChip = null
        goalEt = null
        actionBtn = null
        updateLiveNotification("Ready", running = false)
    }

    private fun setStatus(msg: String, running: Boolean? = null, isError: Boolean = false) {
        scope.launch {
            drawerStatus?.text = msg
            if (isError) {
                buddyView?.mood = BuddyMood.ERROR
            } else if (running == true) {
                buddyView?.mood = if (msg.contains("Vision") || msg.contains("Fast UI") || msg.contains("Starting")) {
                    BuddyMood.THINKING
                } else {
                    if (activeGameMode) BuddyMood.GAME else BuddyMood.ACTING
                }
            } else if (running == false) {
                buddyView?.mood = when {
                    msg.startsWith("Done") -> BuddyMood.HAPPY
                    msg == "Stopped" || msg == "Closed" -> BuddyMood.SLEEPY
                    activeGameMode -> BuddyMood.GAME
                    else -> BuddyMood.IDLE
                }
            }
            if (running != null) {
                actionBtn?.text = if (running) "Stop" else "Go"
                (actionBtn?.background as? GradientDrawable)?.setColor(
                    Color.parseColor(if (running) "#FF6B6B" else "#4E8DF5")
                )
                actionBtn?.setTextColor(Color.WHITE)
                cursorView?.visibility = if (running && Prefs.showAiCursor(this@SkyDroidAccessibilityService)) View.VISIBLE else View.GONE
                updateOverlayFlags(focusable = false, keepScreenOn = running)
            }
            updateLiveNotification(msg, running = running ?: isAgentRunning())
        }
    }

    fun stopAgent(reason: String = "Stopped") {
        val wasRunning = isAgentRunning()
        agentRunId++
        agentJob?.cancel()
        agentJob = null
        macroJob?.cancel()
        macroJob = null
        buddyReturnJob?.cancel()
        buddyReturnJob = null
        buddyMoveAnim?.cancel()
        cursorAnim?.cancel()
        if (Looper.myLooper() == Looper.getMainLooper()) {
            setBuddyPassThrough(false)
        } else {
            mainHandler.post { setBuddyPassThrough(false) }
        }
        releaseWakeLock()
        SkyDroidImeService.instance?.releaseAllHeldKeys()
        annotator.reset()
        FrameDiffVerifier.reset()
        activeSubBoxes = emptyList()
        lastWebGuideNote = ""
        lastTapPx = -1000f
        lastTapPy = -1000f
        sameTapStreak = 0
        lastTapNoChange = false
        stickNoChangeStreak = 0
        lastActionWasStickMove = false
        lastActionBadge = ""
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
            if (pkg != null && TargetPolicy.isAllowedTargetPackage(pkg, packageName)) {
                return ExternalTarget(w.id, pkg, root)
            }
        }
        // Safe fallback to rootInActiveWindow ONLY if it is NOT SkyDroid itself
        val fallback = runCatching { rootInActiveWindow }.getOrNull() ?: return null
        val pkg = fallback.packageName?.toString()
        if (pkg != null && TargetPolicy.isAllowedTargetPackage(pkg, packageName)) {
            return ExternalTarget(fallback.windowId, pkg, fallback)
        }
        return null
    }

    private fun isSelfForeground(): Boolean {
        val activePkg = runCatching { rootInActiveWindow?.packageName?.toString() }.getOrNull()
        return activePkg == packageName
    }

    @Volatile
    private var wakeLock: PowerManager.WakeLock? = null
    private var screenshotGapMs = 900L

    private fun acquireWakeLock() {
        synchronized(wakeLockLock) {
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
    }

    private fun releaseWakeLock() {
        synchronized(wakeLockLock) {
            runCatching {
                if (wakeLock?.isHeld == true) wakeLock?.release()
            }
        }
    }

    fun startAgent(goal: String, fromIsland: Boolean = false, goHomeIfInSelf: Boolean = true) {
        val cleanGoal = goal.trim().ifEmpty {
            if (activeGameMode) "Play the game and keep progressing" else "Inspect the screen and help the user"
        }
        showOverlay(startExpanded = false)
        if (!fromIsland) {
            ChatStore.add(ChatRole.USER_APP, cleanGoal, tag = if (activeGameMode) "Game" else "App")
        }

        val provider = Prefs.getProvider(this)
        if (provider == ProviderType.OLLAMA && Prefs.getVpsUrl(this).isEmpty()) {
            ChatStore.add(ChatRole.ERROR, "No VPS URL set. Open Models to pick Kilo / Keyless Cloud / Phone AI, or enter your VPS URL.")
            setStatus("Pick model", running = false, isError = true)
            return
        }
        if (provider == ProviderType.PHONE_LOCAL && !LocalPhoneEngine.isDownloaded(this, ProviderCatalog.findPhoneModel(Prefs.getPhoneModel(this)))) {
            ChatStore.add(ChatRole.ERROR, "Phone AI model not downloaded yet. Open Models → Phone Local AI → Download.")
            setStatus("Download AI", running = false, isError = true)
            return
        }

        val myRunId = ++agentRunId
        agentJob?.cancel()
        annotator.reset()
        FrameDiffVerifier.reset()
        activeSubBoxes = emptyList()
        lastWebGuideNote = ""
        lastTapPx = -1000f
        lastTapPy = -1000f
        sameTapStreak = 0
        lastTapNoChange = false
        stickNoChangeStreak = 0
        lastActionWasStickMove = false
        lastActionBadge = ""
        screenshotGapMs = 900L
        updateOverlayFlags(focusable = false, keepScreenOn = true)
        acquireWakeLock()

        val activeLabel = aiClient.activeLabel(this)
        val modelHasVision = aiClient.supportsVision(this)
        val speed = Prefs.getSpeed(this)
        val maxSteps = Prefs.getMaxSteps(this)
        val isGame = activeGameMode
        val useFineGrid = Prefs.isFineGridEnabled(this)
        val settleMs = Prefs.settleDelayMs(speed, isGame)
        val maxSide = if (isGame) {
            if (useFineGrid) 560 else 512
        } else {
            if (useFineGrid) 580 else 512
        }
        val capQ = if (isGame) 65 else 66

        lastDeviceProfile = runCatching { DeviceTerminal.profileSummary(this, screenW, screenH, "") }.getOrDefault("")
        lastShellOutput = ""
        ChatStore.add(ChatRole.SYSTEM, "Using $activeLabel\nPhone: $lastDeviceProfile")
        if (isGame && !modelHasVision) {
            ChatStore.add(ChatRole.SYSTEM, "Tip: $activeLabel is text-only; pick Particle 1 VL or Qwen3-VL for games.")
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
                var lastActionWasInteractive = false
                var minCloudGapMs = if (isGame && provider in listOf(ProviderType.KEYLESS, ProviderType.KILO)) 1600L else 0L
                var lastCloudCallAt = 0L
                var limitWaits = 0
                var blindRetries = 0
                currentModelHasVision = modelHasVision

                while (isActive && (maxSteps == 0 || step < maxSteps)) {
                    // Keep Vivo OriginOS / Android Doze from killing long-running sessions.
                    acquireWakeLock()
                    refreshScreenSize()

                    // Never target or screenshot SkyDroid itself, SystemUI, or null windows blindly.
                    val target = resolveExternalTarget()
                    if (target == null) {
                        setStatus("Waiting…", running = true)
                        delay(450)
                        continue
                    }

                    step++
                    val activePkg = target.pkg
                    val gameProfile = if (isGame) {
                        GameKnowledge.resolve(Prefs.getGameProfile(this@SkyDroidAccessibilityService), activePkg, cleanGoal)
                    } else null
                    activeGameProfile = gameProfile

                    val uiBoxes = if (isGame) {
                        emptyList()
                    } else {
                        collectUiBoxes(target.root, limit = 24)
                    }
                    val useUiBoxes = !isGame && uiBoxes.size >= 3
                    if (!modelHasVision && (isGame || !useUiBoxes)) {
                        blindRetries++
                        if (blindRetries >= 2) {
                            val msg = "Text-only model (${activeLabel}) can't see this screen or game — pick a Vision model in Models or open an app with readable buttons. Stopped safely to prevent accidental taps."
                            ChatStore.add(ChatRole.ERROR, msg)
                            setStatus("Paused · no vision", running = false, isError = true)
                            return@launch
                        }
                        delay(400)
                        continue
                    }
                    blindRetries = 0

                    val fineGridNow = Prefs.isFineGridEnabled(this@SkyDroidAccessibilityService)
                    activeBoxes = when {
                        useUiBoxes -> uiBoxes
                        fineGridNow -> ScreenGridMapper.buildFineGrid(screenW, screenH)
                        else -> ScreenGridMapper.buildGrid(screenW, screenH)
                    }
                    val boxTable = if (useUiBoxes) {
                        ScreenGridMapper.formatBoxTable(uiBoxes, maxItems = 24)
                    } else if (fineGridNow) {
                        val cols = if (screenW > screenH) 8 else 6
                        val rows = if (screenW > screenH) 6 else 8
                        "FINE GRID ${cols}x${rows} numbered 1..${activeBoxes.size} (optional sub_box 1..9 zooms 3x3 inside any box)"
                    } else {
                        val (cols, rows) = ScreenGridMapper.gridDims(screenW, screenH)
                        "GRID ${cols}x${rows} numbered 1..${activeBoxes.size} (left-to-right, top-to-bottom)"
                    }
                    val uiHints = ""

                    // Never send images to a text-only model; otherwise hybrid Fast-UI vs Vision.
                    val useVision = modelHasVision && (isGame || !useUiBoxes || repeats >= 2)
                    var jpg: ByteArray? = null
                    var capMs = 0L
                    var diffResult: FrameDiffVerifier.DiffResult? = null
                    var reflexTarget: Pair<Float, Float>? = null

                    if (useVision) {
                        val tCap = System.currentTimeMillis()
                        val cap = captureAnnotatedAiJpeg(maxSide, capQ, isGame, activeBoxes, activeSubBoxes, lastActionWasInteractive)
                        capMs = System.currentTimeMillis() - tCap
                        if (cap.jpeg == null) {
                            capFailures++
                            if (cap.error == "Rate limit") {
                                screenshotGapMs = (screenshotGapMs + 350L).coerceAtMost(2600L)
                            }
                            if (capFailures == 1 || capFailures % 3 == 0) {
                                ChatStore.add(ChatRole.ERROR, "Capture retry ($capFailures): ${cap.error}")
                            }
                            setStatus("Cap retry $capFailures", isError = true)
                            if (!isGame && capFailures >= 10) {
                                setStatus("Cap paused", running = false, isError = true)
                                ChatStore.add(ChatRole.SYSTEM, "Paused after 10 capture failures (${cap.error}).")
                                return@launch
                            }
                            delay(if (cap.error == "Rate limit") 900L else 600L)
                            continue
                        }
                        capFailures = 0
                        if (screenshotGapMs > 900L) {
                            screenshotGapMs = (screenshotGapMs - 120L).coerceAtLeast(900L)
                        }
                        jpg = cap.jpeg
                        reflexTarget = cap.reflexTarget
                        diffResult = if (FrameDiffVerifier.lastDiffNote.isNotEmpty() && lastActionWasInteractive) {
                            FrameDiffVerifier.DiffResult(
                                FrameDiffVerifier.lastChanged,
                                FrameDiffVerifier.lastDiffMad,
                                FrameDiffVerifier.lastDiffNote,
                                FrameDiffVerifier.formatBadge(FrameDiffVerifier.lastChanged)
                            )
                        } else null
                        if (diffResult != null) {
                            lastTapNoChange = !diffResult.changed
                            lastActionBadge = diffResult.badge
                            if (diffResult.changed) {
                                stickNoChangeStreak = 0
                            } else if (lastActionWasStickMove) {
                                stickNoChangeStreak++
                            }
                        }
                    }

                    // Optional ultra-fast Game Mode Reflex pre-step tap on bright moving target
                    if (isGame && Prefs.isReflexModeEnabled(this@SkyDroidAccessibilityService) && reflexTarget != null) {
                        val menuPlayVisible = activePkg.contains("roblox", ignoreCase = true) &&
                            findMenuActionNode(target.root) != null
                        if (!menuPlayVisible && !isSelfForeground()) {
                            val (rx, ry) = reflexTarget
                            val rpx = toScreenX(rx)
                            val rpy = toScreenY(ry)
                            if (!isStatusBarZone(rpy, screenH)) {
                                moveVirtualCursor(rpx, rpy, ripple = true, waitGlide = false)
                                if (dispatchTap(rpx, rpy, 48L)) {
                                    history.add("reflex(${rx.toInt()},${ry.toInt()})")
                                    lastActionBadge = "OK"
                                    setStatus("#$step · REFLEX", running = true)
                                }
                            }
                        }
                    }

                    val lastSummary = history.lastOrNull().orEmpty()
                    val baseNote = when {
                        lastWebGuideNote.isNotEmpty() -> {
                            val guide = lastWebGuideNote
                            lastWebGuideNote = ""
                            "WEB GUIDE: $guide"
                        }
                        lastShellOutput.isNotEmpty() -> {
                            val out = lastShellOutput
                            lastShellOutput = ""
                            "TERMINAL RESULT: $out"
                        }
                        badFormatHint.isNotEmpty() -> badFormatHint
                        lastActionWasInteractive && diffResult != null && !diffResult.changed -> diffResult.note
                        !isGame && lastSummary.startsWith("already_open") ->
                            "ALREADY inside $activePkg. Do NOT use open; tap the matching box ID."
                        !isGame && lastSummary.contains("FAIL") ->
                            "Previous action failed ($lastSummary). Try another box, swipe, or back."
                        repeats >= 2 ->
                            "STUCK: previous action repeated $repeats times. Pick a different spot, firmer hold, swipe, or back."
                        else -> ""
                    }
                    badFormatHint = ""

                    val macroHint = if (step == 1 || repeats >= 2) {
                        runCatching {
                            MacroRecorder.findForGame(
                                this@SkyDroidAccessibilityService,
                                gameProfile?.id.orEmpty(),
                                activePkg
                            )?.let { MacroRecorder.formatForPrompt(it) }
                        }.getOrNull().orEmpty()
                    } else ""

                    val note = listOf(baseNote, macroHint).filter { it.isNotBlank() }.joinToString(" | ")

                    // Adaptive cloud pacing prevents burning free per-minute rate limits during fast movement.
                    if (minCloudGapMs > 0L && lastCloudCallAt > 0L) {
                        val elapsed = System.currentTimeMillis() - lastCloudCallAt
                        if (elapsed < minCloudGapMs) {
                            setStatus("#$step · pacing…", running = true)
                            delay(minCloudGapMs - elapsed)
                        }
                    }

                    val modeTag = if (useVision) "Vision" else "Fast UI"
                    val badgePart = if (lastActionBadge.isNotEmpty()) " · $lastActionBadge" else ""
                    setStatus(
                        if (maxSteps == 0) "#$step · $modeTag$badgePart" else "$step/$maxSteps · $modeTag$badgePart",
                        running = true
                    )

                    lastCloudCallAt = System.currentTimeMillis()
                    val batch = try {
                        withContext(Dispatchers.IO) {
                            aiClient.nextActions(
                                this@SkyDroidAccessibilityService,
                                isGame,
                                cleanGoal,
                                jpg,
                                history,
                                uiHints,
                                note,
                                activePkg,
                                gameProfile,
                                lastDeviceProfile,
                                boxTable
                            )
                        }
                    } catch (ce: kotlinx.coroutines.CancellationException) {
                        throw ce
                    } catch (e: Exception) {
                        consecutiveErrors++
                        val err = e.message ?: "Request failed"
                        if (minCloudGapMs > 0L && (err.contains("429") || err.contains("limit", true))) {
                            minCloudGapMs = (minCloudGapMs + 750L).coerceAtMost(4500L)
                        }
                        if (AiClient.isNonRetryableError(err)) {
                            val rem = AiClient.shortestCooldownRemainingMs()
                            if (isGame && rem in 1_000L..60_000L && limitWaits < 2) {
                                limitWaits++
                                val waitSec = (rem / 1000L).coerceAtLeast(1L)
                                ChatStore.add(ChatRole.SYSTEM, "Rate limit window — auto-resuming in ${waitSec}s ($limitWaits/2).")
                                setStatus("Limit · wait ${waitSec}s", running = true, isError = true)
                                delay(rem + 1200L)
                                continue
                            }
                            ChatStore.add(ChatRole.ERROR, err)
                            setStatus("Paused · limit", running = false, isError = true)
                            return@launch
                        }
                        if (err.startsWith("Non-JSON") || err.startsWith("Empty model")) {
                            badFormatHint = "Reply ONLY JSON: {\"action\":\"tap\",\"box\":2}"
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
                    limitWaits = 0
                    if (minCloudGapMs > 1600L) {
                        minCloudGapMs = (minCloudGapMs - 250L).coerceAtLeast(1600L)
                    }
                    if (!isActive) break
                    val actionsToRun = if (!modelHasVision) batch.actions.take(1) else batch.actions
                    val firstAct = actionsToRun.first()
                    val llmMs = batch.latencyMs

                    if (!isGame && actionsToRun.size == 1 && firstAct.action == "done" &&
                        (lastSummary.contains("FAIL") || lastSummary.startsWith("open_BLOCKED") || lastSummary == "no_input_focus")
                    ) {
                        badFormatHint = "Task not done yet because $lastSummary. Fix it first."
                        ChatStore.add(ChatRole.SYSTEM, "Ignored premature done after $lastSummary — retrying.")
                        delay(settleMs)
                        continue
                    }

                    val sig = actionsToRun.joinToString("|") {
                        "${it.action}:${it.box}:${it.subBox}:${it.x.toInt()}:${it.y.toInt()}:${it.text}:${it.key}:${it.app}:${it.macro}"
                    }
                    if (sig == lastSig) repeats++ else { lastSig = sig; repeats = 0 }

                    setBuddyMood(if (isGame) BuddyMood.GAME else BuddyMood.ACTING)
                    val summaries = mutableListOf<String>()
                    var doneNote: String? = null
                    var executedInteractive = false
                    lastActionWasStickMove = false
                    for ((idx, act) in actionsToRun.withIndex()) {
                        if (!isActive) break
                        if (act.action in INTERACTIVE_ACTIONS) executedInteractive = true
                        val s = executeAction(act, activePkg, target.root)
                        summaries.add(s)
                        history.add(s)
                        if (!isGame && act.action == "done") {
                            doneNote = act.note.ifBlank { "Task completed." }
                            break
                        }
                        if (idx < actionsToRun.lastIndex) {
                            val next = actionsToRun[idx + 1]
                            val safeGap = if ((act.action == "tap" && next.action == "tap") && isLauncherPackage(activePkg)) 460L else 28L
                            delay(safeGap)
                        }
                    }
                    lastActionWasInteractive = executedInteractive

                    val summaryText = summaries.joinToString(" → ")
                    val postBadge = if (lastActionBadge.isNotEmpty()) " · $lastActionBadge" else ""
                    setStatus("#$step · ${llmMs}ms$postBadge", running = true)
                    val extra = if (jpg != null) " · cap ${capMs}ms · ${jpg.size / 1024}KB" else ""
                    val appShort = activePkg.substringAfterLast('.').ifEmpty { "home" }
                    val gameTag = if (gameProfile != null) " · ${gameProfile.name}" else ""
                    val burstTag = if (batch.actions.size > 1) " · x${batch.actions.size}" else ""
                    ChatStore.add(
                        ChatRole.ACTION,
                        "$summaryText\n${batch.raw}",
                        latencyMs = llmMs,
                        tag = "#$step · $modeTag$burstTag$gameTag$postBadge · ${batch.modelUsed} · $appShort$extra"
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
                if (myRunId == agentRunId) {
                    buddyReturnJob?.cancel()
                    setBuddyPassThrough(false)
                    releaseWakeLock()
                }
            }
        }
    }

    /** Builds Set-of-Marks numbered UI boxes (1..limit) for ultra-fast App Mode grounding. */
    private fun collectUiBoxes(root: AccessibilityNodeInfo, limit: Int = 24): List<ScreenBox> {
        if (screenW <= 0 || screenH <= 0) return emptyList()
        val out = mutableListOf<ScreenBox>()
        val rect = Rect()
        val q = ArrayDeque<AccessibilityNodeInfo>()
        q.add(root)
        var visited = 0
        var nextId = 1
        while (q.isNotEmpty() && out.size < limit && visited < 240) {
            val node = q.removeFirst()
            visited++
            val rawText = node.text?.toString()?.trim().orEmpty()
            val rawDesc = node.contentDescription?.toString()?.trim().orEmpty()
            val label = rawText.ifEmpty { rawDesc }
            val interactive = node.isClickable || node.isEditable || node.isCheckable
            if (label.isNotEmpty() && label.length <= 32 && interactive && node.isVisibleToUser && !node.isPassword) {
                node.getBoundsInScreen(rect)
                if (rect.width() > 8 && rect.height() > 8 && rect.centerX() in 0..screenW && rect.centerY() in 0..screenH) {
                    val l = (rect.left * 1000f / screenW.coerceAtLeast(1)).coerceIn(0f, 1000f)
                    val t = (rect.top * 1000f / screenH.coerceAtLeast(1)).coerceIn(0f, 1000f)
                    val r = (rect.right * 1000f / screenW.coerceAtLeast(1)).coerceIn(l, 1000f)
                    val b = (rect.bottom * 1000f / screenH.coerceAtLeast(1)).coerceIn(t, 1000f)
                    val kind = when {
                        node.isEditable -> "[input]"
                        node.isCheckable -> if (node.isChecked) "[on]" else "[off]"
                        else -> ""
                    }
                    out.add(ScreenBox(nextId++, l, t, r, b, "$label$kind", isUiElement = true))
                }
            }
            val cc = node.childCount
            for (i in 0 until cc) {
                runCatching { node.getChild(i) }.getOrNull()?.let { q.add(it) }
            }
        }
        return out
    }

    private suspend fun captureAnnotatedAiJpeg(
        maxSide: Int,
        quality: Int,
        gameMode: Boolean,
        boxes: List<ScreenBox> = emptyList(),
        subBoxes: List<ScreenBox> = emptyList(),
        recordDiff: Boolean = false
    ): CaptureResult {
        val elapsed = System.currentTimeMillis() - lastScreenshotAt
        if (elapsed < screenshotGapMs) {
            delay(screenshotGapMs - elapsed)
        }
        buddyRoot?.visibility = View.INVISIBLE
        cursorView?.visibility = View.INVISIBLE
        demoOverlay?.visibility = View.INVISIBLE
        try {
            delay(45L)
            return suspendCancellableCoroutine<CaptureResult> { cont ->
                try {
                    takeScreenshot(
                        Display.DEFAULT_DISPLAY,
                        mainExecutor,
                        object : TakeScreenshotCallback {
                            override fun onSuccess(screenshot: ScreenshotResult) {
                                lastScreenshotAt = System.currentTimeMillis()
                                val hw = screenshot.hardwareBuffer
                                var wrapped: Bitmap? = null
                                var soft: Bitmap? = null
                                var scaled: Bitmap? = null
                                var annotated: Bitmap? = null
                                try {
                                    wrapped = try {
                                        Bitmap.wrapHardwareBuffer(hw, screenshot.colorSpace)
                                    } catch (_: Throwable) {
                                        Bitmap.wrapHardwareBuffer(hw, null)
                                    }
                                    soft = wrapped?.copy(Bitmap.Config.ARGB_8888, false)
                                    if (soft == null) {
                                        if (cont.isActive) cont.resume(CaptureResult(null, "Blank frame (FLAG_SECURE?)"))
                                        return
                                    }
                                    lastFrameW = soft.width
                                    lastFrameH = soft.height
                                    // Keep gesture coordinate orientation aligned with captured frame (fixes landscape games!)
                                    val frameLandscape = soft.width > soft.height
                                    val screenLandscape = screenW > screenH
                                    if (frameLandscape != screenLandscape) {
                                        val tmp = screenW
                                        screenW = screenH
                                        screenH = tmp
                                    }
                                    val longest = maxOf(soft.width, soft.height).coerceAtLeast(1)
                                    val sBmp = if (longest > maxSide) {
                                        val s = maxSide.toFloat() / longest
                                        val nw = (soft.width * s).toInt().coerceAtLeast(1)
                                        val nh = (soft.height * s).toInt().coerceAtLeast(1)
                                        Bitmap.createScaledBitmap(soft, nw, nh, true)
                                    } else {
                                        soft
                                    }
                                    scaled = sBmp
                                    if (sBmp !== soft) {
                                        soft.recycle()
                                        soft = null
                                    }

                                    // Sample clean pre-annotation frame for accurate diff verification & reflex targeting
                                    val sample = FrameDiffVerifier.sampleBitmap(sBmp, 16, 16)
                                    val diffRes = FrameDiffVerifier.recordFrame(sample)
                                    val diffNote = if (recordDiff && diffRes != null) diffRes.note else ""
                                    val reflexTarget = if (gameMode && Prefs.isReflexModeEnabled(this@SkyDroidAccessibilityService)) {
                                        runCatching { ReflexTracker.findBrightTarget(sBmp) }.getOrNull()
                                    } else null

                                    val aBmp = annotator.annotateForAi(sBmp, gameMode, boxes, subBoxes, diffNote)
                                    annotated = aBmp
                                    if (sBmp !== aBmp) {
                                        sBmp.recycle()
                                        scaled = null
                                    }

                                    val out = ByteArrayOutputStream()
                                    aBmp.compress(Bitmap.CompressFormat.JPEG, quality, out)
                                    if (cont.isActive) cont.resume(CaptureResult(out.toByteArray(), "", sample, reflexTarget))
                                } catch (e: Throwable) {
                                    if (cont.isActive) cont.resume(CaptureResult(null, e.message ?: "Encode error"))
                                } finally {
                                    annotated?.let { if (!it.isRecycled) it.recycle() }
                                    scaled?.let { if (!it.isRecycled) it.recycle() }
                                    soft?.let { if (!it.isRecycled) it.recycle() }
                                    wrapped?.let { if (!it.isRecycled) it.recycle() }
                                    runCatching { hw.close() }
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
                                if (cont.isActive) cont.resume(CaptureResult(null, reason))
                            }
                        }
                    )
                } catch (e: Throwable) {
                    if (cont.isActive) cont.resume(CaptureResult(null, e.message ?: "Screenshot failed"))
                }
            }
        } finally {
            // Guaranteed restore even if coroutine is cancelled mid-screenshot!
            buddyRoot?.visibility = View.VISIBLE
            demoOverlay?.visibility = View.VISIBLE
            if (Prefs.showAiCursor(this) && isAgentRunning() && cursorShown) {
                cursorView?.visibility = View.VISIBLE
            }
        }
    }

    private fun toScreenX(nx: Float): Float = (nx / 1000f * screenW).coerceIn(2f, (screenW - 3).toFloat())
    private fun toScreenY(ny: Float): Float = (ny / 1000f * screenH).coerceIn(2f, (screenH - 3).toFloat())

    private fun resolveTargetXY(act: AgentAction): Pair<Float, Float>? {
        if (act.box > 0) {
            if (act.subBox in 1..9) {
                val parent = activeBoxes.firstOrNull { it.id == act.box } ?: return null
                val subs = ScreenGridMapper.buildSubBoxes(parent)
                activeSubBoxes = subs
                return ScreenGridMapper.resolveCenter(subs, act.subBox)
            }
            activeSubBoxes = emptyList()
            return ScreenGridMapper.resolveCenter(activeBoxes, act.box)
        }
        if (act.subBox in 1..9 && activeSubBoxes.isNotEmpty()) {
            return ScreenGridMapper.resolveCenter(activeSubBoxes, act.subBox)
        }
        activeSubBoxes = emptyList()
        return act.x to act.y
    }

    private suspend fun executeAction(
        act: AgentAction,
        activePkg: String,
        targetRoot: AccessibilityNodeInfo?
    ): String {
        return when (act.action) {
            "tap" -> {
                val targetXy = resolveTargetXY(act)
                if (targetXy == null) {
                    lastActionBadge = "FAIL"
                    "tap_FAIL box#${act.box}_missing"
                } else {
                    val (nx, ny) = targetXy
                    annotator.recordTap(nx, ny)
                    val basePx = toScreenX(nx)
                    val basePy = toScreenY(ny)
                    val isSameSpot = kotlin.math.hypot((basePx - lastTapPx).toDouble(), (basePy - lastTapPy).toDouble()) < 26.0
                    sameTapStreak = if (isSameSpot) sameTapStreak + 1 else 0
                    lastTapPx = basePx
                    lastTapPy = basePy

                    val isRoblox = activePkg.contains("roblox", ignoreCase = true) || activeGameProfile?.id == "roblox"
                    val label = when {
                        act.box > 0 && act.subBox in 1..9 -> "box#${act.box}.${act.subBox}"
                        act.box > 0 -> "box#${act.box}"
                        else -> "(${nx.toInt()},${ny.toInt()})"
                    }

                    // Fix Roblox Play button hover loop: try direct clickable menu node first when repeating / NO_CHANGE
                    val needRobloxRetry = isRoblox && (sameTapStreak >= 1 || lastTapNoChange)
                    val clickedPlayNode = if (needRobloxRetry) {
                        val playNode = findMenuActionNode(targetRoot)
                        playNode != null && runCatching { playNode.performAction(AccessibilityNodeInfo.ACTION_CLICK) }.getOrDefault(false)
                    } else false

                    if (clickedPlayNode) {
                        lastActionBadge = "RETRY"
                        sameTapStreak = 0
                        lastTapNoChange = false
                        "play_node $label"
                    } else {
                        // Apply firmer 110ms press + alternating ±6px jitter when retrying a stuck tap
                        val jitterSign = if (sameTapStreak % 2 == 0) 1f else -1f
                        val retryFirmer = needRobloxRetry || (isSameSpot && lastTapNoChange)
                        val px = if (retryFirmer) (basePx + jitterSign * 6f).coerceIn(2f, (screenW - 3).toFloat()) else basePx
                        val py = if (retryFirmer) (basePy - jitterSign * 6f).coerceIn(2f, (screenH - 3).toFloat()) else basePy
                        if (retryFirmer) lastTapNoChange = false

                        moveVirtualCursor(px, py, ripple = true, waitGlide = !activeGameMode)
                        buddyGlideAndBoop(px, py)
                        // 58ms (Game) / 72ms (App) / 110ms (retry) so 60-120Hz game engines & Vivo UI register the tap!
                        val dur = when {
                            retryFirmer -> 110L
                            activeGameMode -> 58L
                            else -> 72L
                        }
                        var ok = dispatchTap(px, py, dur)
                        var didRetry = retryFirmer
                        if (!ok) {
                            didRetry = true
                            delay(28L)
                            ok = dispatchTap(
                                (px + 4f).coerceIn(2f, (screenW - 3).toFloat()),
                                (py - 4f).coerceIn(2f, (screenH - 3).toFloat()),
                                110L
                            )
                        }
                        if (!ok && (!activeGameMode || isRoblox) && clickNodeAt(px, py, targetRoot)) {
                            lastActionBadge = "RETRY"
                            "click_node $label"
                        } else if (!ok && isRoblox) {
                            val fallbackPlay = findMenuActionNode(targetRoot)
                            if (fallbackPlay != null && runCatching { fallbackPlay.performAction(AccessibilityNodeInfo.ACTION_CLICK) }.getOrDefault(false)) {
                                lastActionBadge = "RETRY"
                                sameTapStreak = 0
                                lastTapNoChange = false
                                "play_node $label"
                            } else {
                                lastActionBadge = "FAIL"
                                "tap_FAIL $label"
                            }
                        } else if (ok) {
                            lastActionBadge = if (didRetry) "RETRY" else "OK"
                            if (didRetry) "tap_retry $label" else "tap $label"
                        } else {
                            lastActionBadge = "FAIL"
                            "tap_FAIL $label"
                        }
                    }
                }
            }
        "double_tap" -> {
            val targetXy = resolveTargetXY(act)
            if (targetXy == null) {
                lastActionBadge = "FAIL"
                "2x_FAIL box#${act.box}_missing"
            } else {
                val (nx, ny) = targetXy
                annotator.recordTap(nx, ny)
                val px = toScreenX(nx)
                val py = toScreenY(ny)
                val hasNode = hasClickableNodeAt(px, py, targetRoot)
                val guard = shouldGuardDoubleTap(currentModelHasVision, activePkg, py, screenH, hasNode)
                moveVirtualCursor(px, py, ripple = true)
                buddyGlideAndBoop(px, py)
                val label = if (act.box > 0) "box#${act.box}" else "(${nx.toInt()},${ny.toInt()})"
                if (guard) {
                    if (isStatusBarZone(py, screenH) || (!hasNode && isLauncherPackage(activePkg))) {
                        lastActionBadge = "OK"
                        "2x_BLOCKED(sleep_guard) $label"
                    } else {
                        val ok = dispatchTap(px, py, 78L)
                        lastActionBadge = if (ok) "OK" else "FAIL"
                        if (ok) "tap_safe(no_2x) $label" else "tap_FAIL $label"
                    }
                } else {
                    val ok1 = dispatchTap(px, py, 52L)
                    delay(70L)
                    moveVirtualCursor(px, py, ripple = true)
                    val ok2 = dispatchTap(px, py, 52L)
                    val ok = ok1 || ok2
                    lastActionBadge = if (ok) "OK" else "FAIL"
                    if (ok) "2x $label" else "2x_FAIL $label"
                }
            }
        }
        "rapid_tap" -> {
            val targetXy = resolveTargetXY(act)
            if (targetXy == null) {
                lastActionBadge = "FAIL"
                "rapid_FAIL box#${act.box}_missing"
            } else {
                val (nx, ny) = targetXy
                annotator.recordTap(nx, ny)
                val px = toScreenX(nx)
                val py = toScreenY(ny)
                val hasNode = hasClickableNodeAt(px, py, targetRoot)
                val guard = shouldGuardDoubleTap(currentModelHasVision, activePkg, py, screenH, hasNode)
                if (guard) {
                    buddyGlideAndBoop(px, py)
                    if (isStatusBarZone(py, screenH) || (!hasNode && isLauncherPackage(activePkg))) {
                        lastActionBadge = "OK"
                        "rapid_BLOCKED(sleep_guard)"
                    } else {
                        val ok = dispatchTap(px, py, 78L)
                        lastActionBadge = if (ok) "OK" else "FAIL"
                        if (ok) "tap_safe(no_rapid)" else "tap_FAIL"
                    }
                } else {
                    val n = act.count.coerceIn(2, 12)
                    val gap = act.ms.coerceIn(48L, 260L)
                    var hits = 0
                    buddyGlideAndBoop(px, py)
                    repeat(n) {
                        moveVirtualCursor(px, py, ripple = true)
                        if (dispatchTap(px, py, 48L)) hits++
                        delay(gap.coerceAtLeast(22L))
                    }
                    lastActionBadge = if (hits > 0) "OK" else "FAIL"
                    "rapid $hits/$n"
                }
            }
        }
        "long_press", "hold" -> {
            val targetXy = resolveTargetXY(act)
            if (targetXy == null) {
                lastActionBadge = "FAIL"
                "hold_FAIL box#${act.box}_missing"
            } else {
                val (nx, ny) = targetXy
                annotator.recordTap(nx, ny)
                val px = toScreenX(nx)
                val py = toScreenY(ny)
                moveVirtualCursor(px, py, ripple = true)
                buddyGlideAndBoop(px, py)
                val dur = if (act.action == "hold") act.ms.coerceIn(160L, 4000L) else 650L
                val ok = dispatchTap(px, py, dur)
                lastActionBadge = if (ok) "OK" else "FAIL"
                if (ok) "hold ${dur}ms" else "hold_FAIL"
            }
        }
        "swipe" -> {
            val p1 = if (act.fromBox > 0) ScreenGridMapper.resolveCenter(activeBoxes, act.fromBox) else null
            val p2 = if (act.toBox > 0) ScreenGridMapper.resolveCenter(activeBoxes, act.toBox) else null
            val nx1 = p1?.first ?: act.x
            val ny1 = p1?.second ?: act.y
            val nx2 = p2?.first ?: act.x2
            val ny2 = p2?.second ?: act.y2
            annotator.recordSwipe(nx1, ny1, nx2, ny2)
            val x1 = toScreenX(nx1)
            val y1 = toScreenY(ny1)
            val x2 = toScreenX(nx2)
            val y2 = toScreenY(ny2)
            val asStickDrag = activeGameMode && isStickDragInGame(nx1, ny1, nx2, ny2)
            if (asStickDrag) {
                lastActionWasStickMove = true
                moveVirtualCursor(x2, y2, ripple = true, waitGlide = false)
                val holdMs = act.ms.coerceIn(480L, 3000L)
                val ok = dispatchJoystickHold(x1, y1, x2, y2, holdMs)
                lastActionBadge = if (ok) "OK" else "FAIL"
                if (ok) "stick_drag ${holdMs}ms" else "stick_drag_FAIL"
            } else {
                moveVirtualCursor(x1, y1, ripple = false)
                val ok = dispatchSwipe(x1, y1, x2, y2, act.ms.coerceIn(100L, 1200L))
                moveVirtualCursor(x2, y2, ripple = true)
                lastActionBadge = if (ok) "OK" else "FAIL"
                if (ok) "swipe" else "swipe_FAIL"
            }
        }
        "move" -> {
            val dir = act.key.ifBlank { act.text }.ifBlank { "up" }.lowercase().trim()
            annotator.recordKey(dir)
            val res = pressVirtualKey(dir, act.ms.coerceIn(450L, 3500L), targetRoot)
            lastActionBadge = if (res.ok) "OK" else "FAIL"
            res.label
        }
        "move_jump" -> {
            val dir = act.key.ifBlank { act.text }.ifBlank { "up" }.lowercase().trim()
            annotator.recordKey("$dir+JUMP")
            val res = moveAndJump(dir, act.ms.coerceIn(480L, 3200L))
            lastActionBadge = if (res.ok) "OK" else "FAIL"
            res.label
        }
        "dual" -> {
            annotator.recordTap(act.x2, act.y2)
            moveVirtualCursor(toScreenX(act.x2), toScreenY(act.y2), ripple = true)
            val ok = dispatchDualTouch(
                toScreenX(act.x), toScreenY(act.y),
                toScreenX(act.x2), toScreenY(act.y2),
                act.ms.coerceIn(140L, 2500L)
            )
            lastActionBadge = if (ok) "OK" else "FAIL"
            if (ok) "dual" else "dual_FAIL"
        }
        "browse" -> {
            val q = act.text.ifBlank { act.note }.trim()
            val guide = withContext(Dispatchers.IO) { GameWebGuide.lookup(q) }
            lastWebGuideNote = guide.take(360)
            ChatStore.add(ChatRole.SYSTEM, "Guide ($q): ${guide.take(240)}", tag = "Web")
            lastActionBadge = "OK"
            "browse(${q.take(24)})"
        }
        "macro" -> {
            val name = act.macro.ifBlank { act.text }.trim()
            val saved = MacroRecorder.loadMacro(this@SkyDroidAccessibilityService, name)
            if (saved == null) {
                lastActionBadge = "FAIL"
                "macro_FAIL($name)"
            } else {
                val ok = executeMacroSteps(saved)
                lastActionBadge = if (ok) "OK" else "FAIL"
                "macro(${saved.name}:${saved.steps.size})"
            }
        }
        "shell" -> {
            val cmd = act.text.ifBlank { "device" }
            val out = withContext(Dispatchers.IO) {
                DeviceTerminal.exec(this@SkyDroidAccessibilityService, cmd, screenW, screenH)
            }
            lastShellOutput = out.take(320)
            lastActionBadge = "OK"
            "shell($cmd)→${out.take(56)}"
        }
        "type" -> {
            annotator.recordKey(act.text.take(10))
            val imeOk = SkyDroidImeService.instance?.commitTextSafe(act.text) == true
            if (imeOk) {
                lastActionBadge = "OK"
                "ime_type(${act.text.take(14)})"
            } else if (typeTextIntoFocused(act.text, targetRoot)) {
                lastActionBadge = "OK"
                "type(${act.text.take(14)})"
            } else {
                lastActionBadge = "FAIL"
                "no_input_focus"
            }
        }
        "key" -> {
            val k = act.key.lowercase().trim()
            annotator.recordKey(k)
            val res = pressVirtualKey(k, act.ms.coerceIn(180L, 2800L), targetRoot)
            lastActionBadge = if (res.ok) "OK" else "FAIL"
            res.label
        }
        "open" -> {
            val targetPkg = withContext(Dispatchers.IO) { resolveAppPackage(act.app) }
            when {
                targetPkg == null || targetPkg == packageName -> {
                    lastActionBadge = "FAIL"
                    "open_BLOCKED(${act.app})"
                }
                targetPkg == activePkg -> "already_open(${act.app})"
                launchPackage(targetPkg) -> {
                    delay(650)
                    lastActionBadge = "OK"
                    "open(${act.app})"
                }
                else -> {
                    lastActionBadge = "FAIL"
                    "open_FAIL(${act.app})"
                }
            }
        }
        "wait" -> {
            delay(act.ms)
            "wait ${act.ms}ms"
        }
        "done" -> "done"
        else -> "noop(${act.action})"
        }
    }

    /** Scans the active window for a visible Play/Join/Start menu button (fixes Roblox experience launch hover bug). */
    private fun findMenuActionNode(targetRoot: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
        val root = targetRoot ?: resolveExternalTarget()?.root ?: return null
        if (root.packageName?.toString() == packageName) return null
        val q = ArrayDeque<AccessibilityNodeInfo>()
        q.add(root)
        var visited = 0
        while (q.isNotEmpty() && visited < 280) {
            val node = q.removeFirst()
            visited++
            val matches = isMenuPlayLabel(node.text) || isMenuPlayLabel(node.contentDescription)
            if (matches && node.isVisibleToUser && node.isEnabled) {
                if (node.isClickable) return node
                var parent = runCatching { node.parent }.getOrNull()
                var depth = 0
                while (parent != null && depth < 3) {
                    val cur = parent
                    if (cur.isClickable && cur.isVisibleToUser && cur.isEnabled) return cur
                    parent = runCatching { cur.parent }.getOrNull()
                    depth++
                }
            }
            val cc = node.childCount
            for (i in 0 until cc) {
                runCatching { node.getChild(i) }.getOrNull()?.let { q.add(it) }
            }
        }
        return null
    }

    /** Checks whether a visible enabled clickable node exists under (px, py) without clicking it. */
    private fun hasClickableNodeAt(px: Float, py: Float, targetRoot: AccessibilityNodeInfo?): Boolean {
        val root = targetRoot ?: resolveExternalTarget()?.root ?: return false
        val rect = Rect()
        val q = ArrayDeque<AccessibilityNodeInfo>()
        q.add(root)
        var visited = 0
        while (q.isNotEmpty() && visited < 220) {
            val node = q.removeFirst()
            visited++
            node.getBoundsInScreen(rect)
            if (rect.width() > 0 && rect.height() > 0 &&
                rect.contains(px.toInt(), py.toInt()) && node.isVisibleToUser && node.isEnabled
            ) {
                // Skip full-screen launcher workspace container itself!
                val fullScreen = rect.width() >= (screenW * 0.9f) && rect.height() >= (screenH * 0.85f)
                if (node.isClickable && !fullScreen) return true
                val cc = node.childCount
                for (i in 0 until cc) {
                    runCatching { node.getChild(i) }.getOrNull()?.let { q.add(it) }
                }
            }
        }
        return false
    }

    /** Fallback for App Mode & stuck menus: walks visible nodes at (px, py) and invokes ACTION_CLICK on closest clickable ancestor. */
    private fun clickNodeAt(px: Float, py: Float, targetRoot: AccessibilityNodeInfo?): Boolean {
        val root = targetRoot ?: resolveExternalTarget()?.root ?: return false
        val rect = Rect()
        val q = ArrayDeque<AccessibilityNodeInfo>()
        q.add(root)
        var best: AccessibilityNodeInfo? = null
        var bestArea = Long.MAX_VALUE
        var visited = 0
        while (q.isNotEmpty() && visited < 260) {
            val node = q.removeFirst()
            visited++
            node.getBoundsInScreen(rect)
            if (rect.width() > 0 && rect.height() > 0 &&
                rect.contains(px.toInt(), py.toInt()) && node.isVisibleToUser && node.isEnabled
            ) {
                val area = (rect.width().toLong() * rect.height().toLong()).coerceAtLeast(1L)
                if (node.isClickable && area < bestArea) {
                    best = node
                    bestArea = area
                }
                val cc = node.childCount
                for (i in 0 until cc) {
                    runCatching { node.getChild(i) }.getOrNull()?.let { q.add(it) }
                }
            }
        }
        return best?.let { runCatching { it.performAction(AccessibilityNodeInfo.ACTION_CLICK) }.getOrDefault(false) } == true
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
        val sx = x.coerceIn(2f, (screenW - 3).toFloat())
        val sy = y.coerceIn(2f, (screenH - 3).toFloat())
        val p = Path().apply {
            moveTo(sx, sy)
            lineTo(sx + 1f, sy + 1f)
        }
        val stroke = GestureDescription.StrokeDescription(p, 0L, durationMs.coerceAtLeast(45L))
        return dispatchGestureSafe(GestureDescription.Builder().addStroke(stroke).build())
    }

    /**
     * Pushes a virtual thumbstick quickly out of its deadzone (85ms) and then HOLDS it pinned
     * at full deflection using Android's continueStroke API — ZERO premature ACTION_UP!
     */
    private suspend fun dispatchJoystickHold(
        x1: Float, y1: Float, x2: Float, y2: Float, holdMs: Long
    ): Boolean = suspendCancellableCoroutine { cont ->
        val sx = x1.coerceIn(2f, (screenW - 3).toFloat())
        val sy = y1.coerceIn(2f, (screenH - 3).toFloat())
        val ex = x2.coerceIn(2f, (screenW - 3).toFloat())
        val ey = y2.coerceIn(2f, (screenH - 3).toFloat())
        val epsX = if (ex > screenW - 6f) -0.5f else 0.5f
        val epsY = if (ey > screenH - 6f) -0.5f else 0.5f
        val pushDur = 85L
        val holdDur = holdMs.coerceIn(220L, 3500L)

        val pushPath = Path().apply {
            moveTo(sx, sy)
            lineTo(ex, ey)
        }
        val pushStroke = GestureDescription.StrokeDescription(pushPath, 0L, pushDur, true)
        val pushGesture = GestureDescription.Builder().addStroke(pushStroke).build()

        val holdCallback = object : GestureResultCallback() {
            override fun onCompleted(g: GestureDescription?) {
                if (cont.isActive) cont.resume(true)
            }
            override fun onCancelled(g: GestureDescription?) {
                if (cont.isActive) cont.resume(false)
            }
        }
        val pushCallback = object : GestureResultCallback() {
            override fun onCompleted(g: GestureDescription?) {
                if (!cont.isActive) return
                val holdPath = Path().apply {
                    moveTo(ex, ey)
                    lineTo(ex + epsX, ey + epsY)
                }
                val acceptedHold = try {
                    val holdStroke = pushStroke.continueStroke(holdPath, 0L, holdDur, false)
                    dispatchGesture(
                        GestureDescription.Builder().addStroke(holdStroke).build(),
                        holdCallback,
                        mainHandler
                    )
                } catch (_: RuntimeException) {
                    false
                }
                if (!acceptedHold && cont.isActive) cont.resume(false)
            }
            override fun onCancelled(g: GestureDescription?) {
                if (cont.isActive) cont.resume(false)
            }
        }
        val acceptedPush = try {
            dispatchGesture(pushGesture, pushCallback, mainHandler)
        } catch (_: RuntimeException) {
            false
        }
        if (!acceptedPush && cont.isActive) cont.resume(false)
    }

    /** Simultaneous 2-finger gesture: push & hold virtual thumbstick while tapping Jump! */
    private suspend fun dispatchMoveAndJump(
        x1: Float, y1: Float, x2: Float, y2: Float,
        jx: Float, jy: Float, holdMs: Long
    ): Boolean = suspendCancellableCoroutine { cont ->
        val sx = x1.coerceIn(2f, (screenW - 3).toFloat())
        val sy = y1.coerceIn(2f, (screenH - 3).toFloat())
        val ex = x2.coerceIn(2f, (screenW - 3).toFloat())
        val ey = y2.coerceIn(2f, (screenH - 3).toFloat())
        val cjx = jx.coerceIn(2f, (screenW - 3).toFloat())
        val cjy = jy.coerceIn(2f, (screenH - 3).toFloat())
        val epsX = if (ex > screenW - 6f) -0.5f else 0.5f
        val epsY = if (ey > screenH - 6f) -0.5f else 0.5f
        val pushDur = 85L
        val holdDur = holdMs.coerceIn(280L, 3200L)

        val pushPath = Path().apply {
            moveTo(sx, sy)
            lineTo(ex, ey)
        }
        val pushStroke = GestureDescription.StrokeDescription(pushPath, 0L, pushDur, true)
        val pushGesture = GestureDescription.Builder().addStroke(pushStroke).build()

        val holdCallback = object : GestureResultCallback() {
            override fun onCompleted(g: GestureDescription?) {
                if (cont.isActive) cont.resume(true)
            }
            override fun onCancelled(g: GestureDescription?) {
                if (cont.isActive) cont.resume(false)
            }
        }
        val pushCallback = object : GestureResultCallback() {
            override fun onCompleted(g: GestureDescription?) {
                if (!cont.isActive) return
                val holdPath = Path().apply {
                    moveTo(ex, ey)
                    lineTo(ex + epsX, ey + epsY)
                }
                val jumpPath = Path().apply {
                    moveTo(cjx, cjy)
                    lineTo(cjx + 1f, cjy + 1f)
                }
                val acceptedHold = try {
                    val holdStroke = pushStroke.continueStroke(holdPath, 0L, holdDur, false)
                    val jumpStroke = GestureDescription.StrokeDescription(jumpPath, 100L, 76L)
                    dispatchGesture(
                        GestureDescription.Builder()
                            .addStroke(holdStroke)
                            .addStroke(jumpStroke)
                            .build(),
                        holdCallback,
                        mainHandler
                    )
                } catch (_: RuntimeException) {
                    false
                }
                if (!acceptedHold && cont.isActive) cont.resume(false)
            }
            override fun onCancelled(g: GestureDescription?) {
                if (cont.isActive) cont.resume(false)
            }
        }
        val acceptedPush = try {
            dispatchGesture(pushGesture, pushCallback, mainHandler)
        } catch (_: RuntimeException) {
            false
        }
        if (!acceptedPush && cont.isActive) cont.resume(false)
    }

    private suspend fun dispatchSwipe(x1: Float, y1: Float, x2: Float, y2: Float, durationMs: Long): Boolean {
        val p = Path().apply {
            moveTo(x1.coerceIn(2f, (screenW - 3).toFloat()), y1.coerceIn(2f, (screenH - 3).toFloat()))
            lineTo(x2.coerceIn(2f, (screenW - 3).toFloat()), y2.coerceIn(2f, (screenH - 3).toFloat()))
        }
        val stroke = GestureDescription.StrokeDescription(p, 0L, durationMs)
        return dispatchGestureSafe(GestureDescription.Builder().addStroke(stroke).build())
    }

    private suspend fun dispatchDualTouch(
        x1: Float, y1: Float, x2: Float, y2: Float, durationMs: Long
    ): Boolean {
        val cx1 = x1.coerceIn(2f, (screenW - 3).toFloat())
        val cy1 = y1.coerceIn(2f, (screenH - 3).toFloat())
        val cx2 = x2.coerceIn(2f, (screenW - 3).toFloat())
        val cy2 = y2.coerceIn(2f, (screenH - 3).toFloat())
        val p1 = Path().apply { moveTo(cx1, cy1); lineTo(cx1 + 1f, cy1 + 1f) }
        val p2 = Path().apply { moveTo(cx2, cy2); lineTo(cx2 + 1f, cy2 + 1f) }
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
        val focused = runCatching { root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) }.getOrNull()
        if (focused != null && runCatching { focused.refresh() }.getOrDefault(false) && focused.isEditable &&
            focused.isEnabled && !focused.isPassword && !isSensitiveInput(focused.inputType)
        ) {
            return focused
        }
        val q = ArrayDeque<AccessibilityNodeInfo>()
        q.add(root)
        var visited = 0
        while (q.isNotEmpty() && visited < 260) {
            val node = q.removeFirst()
            visited++
            if (node.isEditable && node.isVisibleToUser && node.isEnabled &&
                !node.isPassword && !isSensitiveInput(node.inputType)
            ) {
                return node
            }
            val cc = node.childCount
            for (i in 0 until cc) {
                runCatching { node.getChild(i) }.getOrNull()?.let { q.add(it) }
            }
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

    private data class HudCoords(
        val stickNx: Float, val stickNy: Float,
        val jumpNx: Float, val jumpNy: Float,
        val fireNx: Float, val fireNy: Float,
        val playNx: Float, val playNy: Float
    )

    private fun resolveHudCoords(): HudCoords {
        val gp = activeGameProfile
        val gameId = gp?.id.orEmpty()
        val stickCal = if (gameId.isNotEmpty()) runCatching { HudCalibrator.getOverride(this, gameId, "stick") }.getOrNull() else null
        val jumpCal = if (gameId.isNotEmpty()) runCatching { HudCalibrator.getOverride(this, gameId, "jump") }.getOrNull() else null
        val fireCal = if (gameId.isNotEmpty()) runCatching { HudCalibrator.getOverride(this, gameId, "fire") }.getOrNull() else null
        val playCal = if (gameId.isNotEmpty()) runCatching { HudCalibrator.getOverride(this, gameId, "play") }.getOrNull() else null
        return HudCoords(
            stickNx = stickCal?.first ?: gp?.stickX ?: 180f,
            stickNy = stickCal?.second ?: gp?.stickY ?: 750f,
            jumpNx = jumpCal?.first ?: gp?.jumpX ?: 870f,
            jumpNy = jumpCal?.second ?: gp?.jumpY ?: 760f,
            fireNx = fireCal?.first ?: gp?.fireX ?: 780f,
            fireNy = fireCal?.second ?: gp?.fireY ?: 640f,
            playNx = playCal?.first ?: 500f,
            playNy = playCal?.second ?: 720f
        )
    }

    private suspend fun moveAndJump(dir: String, holdMs: Long): KeyResult {
        val vec = parseMoveVector(dir) ?: (0f to -1f)
        val hud = resolveHudCoords()
        val sx = toScreenX(hud.stickNx)
        val sy = toScreenY(hud.stickNy)
        val jx = toScreenX(hud.jumpNx)
        val jy = toScreenY(hud.jumpNy)
        val r = (0.145f * screenW.coerceAtMost(screenH)).coerceIn(85f, 240f)
        val ex = (sx + vec.first * r).coerceIn(4f, (screenW - 5).toFloat())
        val ey = (sy + vec.second * r).coerceIn(4f, (screenH - 5).toFloat())
        val endNx = (ex * 1000f / screenW.coerceAtLeast(1)).coerceIn(0f, 1000f)
        val endNy = (ey * 1000f / screenH.coerceAtLeast(1)).coerceIn(0f, 1000f)
        annotator.recordSwipe(hud.stickNx, hud.stickNy, endNx, endNy)
        moveVirtualCursor(ex, ey, ripple = true, waitGlide = false)
        lastActionWasStickMove = true
        val ok = dispatchMoveAndJump(sx, sy, ex, ey, jx, jy, holdMs)
        return if (ok) {
            KeyResult(true, "move_jump($dir ${holdMs}ms)")
        } else {
            // Fallback to sequential move then jump if device rejects simultaneous multi-stroke
            val mOk = dispatchJoystickHold(sx, sy, ex, ey, holdMs)
            val jOk = dispatchTap(jx, jy, 76L)
            KeyResult(mOk || jOk, if (mOk || jOk) "move_jump_seq($dir)" else "move_jump_FAIL($dir)")
        }
    }

    /**
     * Game-aware smart routing:
     * - System keys (back/home/recents/notifications) use Accessibility global actions.
     * - In Game Mode with NO text field focused, movement/action keys use TRUE push-and-HOLD
     *   virtual thumbstick touch FIRST (mobile games like Roblox/Minecraft/Poppy ignore IME
     *   InputConnection KeyEvents even when sendKeyEvent returns true!). If 2 consecutive stick
     *   moves show NO_CHANGE, Auto mode falls back to real SOURCE_KEYBOARD IME keys.
     * - In App Mode or when a text field is focused, real SkyDroidImeService KeyEvents run first.
     */
    private suspend fun pressVirtualKey(key: String, holdMs: Long, targetRoot: AccessibilityNodeInfo?): KeyResult {
        when (key) {
            "escape", "esc" -> {
                if (activeGameMode) {
                    val ime = SkyDroidImeService.instance
                    if (ime != null && ime.sendKey("esc", holdMs.coerceIn(50L, 150L))) {
                        return KeyResult(true, "ime_key(esc)")
                    }
                }
                val ok = performGlobalAction(GLOBAL_ACTION_BACK)
                return KeyResult(ok, if (ok) "key(back)" else "key_FAIL(back)")
            }
            "back" -> {
                val ok = performGlobalAction(GLOBAL_ACTION_BACK)
                return KeyResult(ok, if (ok) "key(back)" else "key_FAIL(back)")
            }
            "home" -> {
                val ok = performGlobalAction(GLOBAL_ACTION_HOME)
                return KeyResult(ok, if (ok) "key(home)" else "key_FAIL(home)")
            }
            "recents", "overview" -> {
                val ok = performGlobalAction(GLOBAL_ACTION_RECENTS)
                return KeyResult(ok, if (ok) "key(recents)" else "key_FAIL(recents)")
            }
            "notifications" -> {
                val ok = performGlobalAction(GLOBAL_ACTION_NOTIFICATIONS)
                return KeyResult(ok, if (ok) "key(notifications)" else "key_FAIL(notifications)")
            }
        }

        val hasEditableFocus = findEditableNode(targetRoot) != null
        val moveVec = parseMoveVector(key)
        val isGameActionKey = moveVec != null || key in setOf("space", "jump", "fire", "attack", "e", "f", "play", "start")

        if (activeGameMode && !hasEditableFocus && isGameActionKey) {
            // If 2 consecutive virtual-stick moves produced NO_CHANGE, try real OS SOURCE_KEYBOARD keys first!
            if (moveVec != null && stickNoChangeStreak >= 2) {
                stickNoChangeStreak = 0
                val ime = SkyDroidImeService.instance
                if (ime != null && ime.sendKey(key, holdMs)) {
                    return KeyResult(true, "ime_key($key ${holdMs}ms)")
                }
            }

            val hud = resolveHudCoords()
            val sx = toScreenX(hud.stickNx)
            val sy = toScreenY(hud.stickNy)
            val jx = toScreenX(hud.jumpNx)
            val jy = toScreenY(hud.jumpNy)
            val fx = toScreenX(hud.fireNx)
            val fy = toScreenY(hud.fireNy)
            val baseR = (0.145f * screenW.coerceAtMost(screenH)).coerceIn(85f, 240f)
            val edgeX = (screenW * 0.035f).coerceAtLeast(18f)
            val edgeY = (screenH * 0.06f).coerceAtLeast(28f)
            if (moveVec != null) {
                val stickHold = holdMs.coerceIn(450L, 3500L)
                val ex = (sx + moveVec.first * baseR).coerceIn(edgeX, (screenW - edgeX).coerceAtLeast(edgeX + 1f))
                val ey = (sy + moveVec.second * baseR).coerceIn(edgeY, (screenH - edgeY).coerceAtLeast(edgeY + 1f))
                val endNx = (ex * 1000f / screenW.coerceAtLeast(1)).coerceIn(0f, 1000f)
                val endNy = (ey * 1000f / screenH.coerceAtLeast(1)).coerceIn(0f, 1000f)
                annotator.recordSwipe(hud.stickNx, hud.stickNy, endNx, endNy)
                moveVirtualCursor(ex, ey, ripple = true, waitGlide = false)
                lastActionWasStickMove = true
                val ok = dispatchJoystickHold(sx, sy, ex, ey, stickHold)
                return KeyResult(ok, if (ok) "stick($key ${stickHold}ms)" else "stick_FAIL($key)")
            }
            when (key) {
                "space", "jump" -> {
                    annotator.recordTap(hud.jumpNx, hud.jumpNy)
                    moveVirtualCursor(jx, jy, ripple = true, waitGlide = false)
                    val ok = dispatchTap(jx, jy, 78L)
                    return KeyResult(ok, if (ok) "jump" else "jump_FAIL")
                }
                "fire", "attack", "e", "f" -> {
                    annotator.recordTap(hud.fireNx, hud.fireNy)
                    moveVirtualCursor(fx, fy, ripple = true, waitGlide = false)
                    val ok = dispatchTap(fx, fy, holdMs.coerceIn(68L, 1800L))
                    return KeyResult(ok, if (ok) "action($key)" else "action_FAIL($key)")
                }
                "play", "start" -> {
                    val menuBtn = findMenuActionNode(targetRoot)
                    if (menuBtn != null && runCatching { menuBtn.performAction(AccessibilityNodeInfo.ACTION_CLICK) }.getOrDefault(false)) {
                        return KeyResult(true, "play_node")
                    }
                    val plx = toScreenX(hud.playNx)
                    val ply = toScreenY(hud.playNy)
                    annotator.recordTap(hud.playNx, hud.playNy)
                    moveVirtualCursor(plx, ply, ripple = true, waitGlide = false)
                    val ok = dispatchTap(plx, ply, 110L)
                    return KeyResult(ok, if (ok) "play" else "play_FAIL")
                }
            }
        }

        // App Mode, focused text field, or non-movement typing keys -> real OS keyboard IME first!
        val ime = SkyDroidImeService.instance
        if (ime != null && ime.sendKey(key, holdMs)) {
            return KeyResult(true, "ime_key($key)")
        }
        when (key) {
            "enter", "return" -> {
                val ok = findEditableNode(targetRoot)?.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id) == true
                return KeyResult(ok, if (ok) "enter" else "enter_FAIL")
            }
            "backspace" -> {
                val node = findEditableNode(targetRoot) ?: return KeyResult(false, "backspace_no_input")
                val cur = node.text?.toString().orEmpty()
                val ok = if (cur.isNotEmpty()) {
                    node.performAction(
                        AccessibilityNodeInfo.ACTION_SET_TEXT,
                        Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, cur.dropLast(1)) }
                    )
                } else false
                return KeyResult(ok, if (ok) "backspace" else "backspace_FAIL")
            }
            "space" -> {
                val node = findEditableNode(targetRoot) ?: return KeyResult(false, "space_no_input")
                val cur = node.text?.toString().orEmpty()
                val ok = node.performAction(
                    AccessibilityNodeInfo.ACTION_SET_TEXT,
                    Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, "$cur ") }
                )
                return KeyResult(ok, if (ok) "space" else "space_FAIL")
            }
        }
        return KeyResult(false, "key_FAIL($key)")
    }

    private suspend fun executeMacroSteps(macro: SavedMacro): Boolean {
        refreshScreenSize()
        var anyOk = false
        for (step in macro.steps) {
            val ok = when (step.action) {
                "swipe" -> {
                    val x1 = toScreenX(step.x)
                    val y1 = toScreenY(step.y)
                    val x2 = toScreenX(step.x2)
                    val y2 = toScreenY(step.y2)
                    moveVirtualCursor(x1, y1, ripple = false)
                    val res = dispatchSwipe(x1, y1, x2, y2, step.holdMs.coerceIn(80L, 2000L))
                    moveVirtualCursor(x2, y2, ripple = true)
                    res
                }
                else -> {
                    val px = toScreenX(step.x)
                    val py = toScreenY(step.y)
                    moveVirtualCursor(px, py, ripple = true)
                    dispatchTap(px, py, step.holdMs.coerceIn(48L, 4000L))
                }
            }
            if (ok) anyOk = true
            delay(step.delayAfterMs.coerceIn(40L, 4000L))
        }
        return anyOk
    }

    /** Replays a saved user-demonstrated macro cleanly in the background. */
    fun playMacro(name: String): Boolean {
        val macro = MacroRecorder.loadMacro(this, name) ?: return false
        macroJob?.cancel()
        setStatus("Macro: ${macro.name}", running = true)
        ChatStore.add(ChatRole.SYSTEM, "Replaying ${MacroRecorder.formatForPrompt(macro)}", tag = "Macro")
        macroJob = scope.launch {
            try {
                val ok = executeMacroSteps(macro)
                setStatus(if (ok) "Macro OK" else "Macro FAIL", running = false, isError = !ok)
            } catch (_: kotlinx.coroutines.CancellationException) {
                // Cancelled cleanly
            }
        }
        return true
    }

    /**
     * Starts interactive Demo Pad recording: displays a transparent overlay that records the
     * user's taps/swipes AND replays each gesture straight through to the game underneath.
     */
    @android.annotation.SuppressLint("ClickableViewAccessibility")
    fun startDemoRecording(name: String) {
        if (!::wm.isInitialized) return
        stopDemoRecording()
        refreshScreenSize()
        val gameId = activeGameProfile?.id ?: resolveExternalTarget()?.pkg.orEmpty()
        MacroRecorder.startRecording(name, gameId)
        lastDemoStepAt = 0L

        val container = android.widget.FrameLayout(this).apply {
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            background = GradientDrawable().apply {
                setColor(0x0D7C6CF6)
                setStroke(dp(2), 0x887C6CF6.toInt())
            }
        }

        val pill = TextView(this).apply {
            text = "Done Demo (0)"
            textSize = 13f
            setTextColor(Color.WHITE)
            setPadding(dp(18), dp(10), dp(18), dp(10))
            elevation = dp(10).toFloat()
            background = GradientDrawable().apply {
                setColor(0xEB1B2230.toInt())
                cornerRadius = dp(999).toFloat()
                setStroke(2, 0xFF7C6CF6.toInt())
            }
            setOnClickListener {
                stopDemoRecording()
            }
        }
        demoPillView = pill

        val pillLp = android.widget.FrameLayout.LayoutParams(
            android.widget.FrameLayout.LayoutParams.WRAP_CONTENT,
            android.widget.FrameLayout.LayoutParams.WRAP_CONTENT,
            Gravity.TOP or Gravity.CENTER_HORIZONTAL
        ).apply {
            topMargin = dp(48)
        }
        container.addView(pill, pillLp)

        var downX = 0f
        var downY = 0f
        var downAt = 0L
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            setFitInsetsTypes(0)
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            setTitle("SkyDroid demo pad")
        }

        val baseFlags = params.flags
        val activePassthroughs = java.util.concurrent.atomic.AtomicInteger(0)
        container.setOnTouchListener { _, ev ->
            when (ev.actionMasked) {
                android.view.MotionEvent.ACTION_DOWN -> {
                    downX = ev.rawX
                    downY = ev.rawY
                    downAt = System.currentTimeMillis()
                    true
                }
                android.view.MotionEvent.ACTION_CANCEL -> true
                android.view.MotionEvent.ACTION_UP -> {
                    refreshScreenSize()
                    val upAt = System.currentTimeMillis()
                    val upX = ev.rawX
                    val upY = ev.rawY
                    val w = screenW.coerceAtLeast(1).toFloat()
                    val h = screenH.coerceAtLeast(1).toFloat()
                    val nx1 = (downX / w * 1000f).coerceIn(0f, 1000f)
                    val ny1 = (downY / h * 1000f).coerceIn(0f, 1000f)
                    val nx2 = (upX / w * 1000f).coerceIn(0f, 1000f)
                    val ny2 = (upY / h * 1000f).coerceIn(0f, 1000f)
                    val dist = kotlin.math.hypot((upX - downX).toDouble(), (upY - downY).toDouble())
                    val holdMs = (upAt - downAt).coerceIn(48L, 4000L)
                    val delayAfterMs = if (lastDemoStepAt > 0L) (downAt - lastDemoStepAt).coerceIn(40L, 4000L) else 200L
                    lastDemoStepAt = upAt
                    val isSwipe = dist >= dp(18)
                    val step = if (isSwipe) {
                        MacroStep("swipe", nx1, ny1, nx2, ny2, holdMs, delayAfterMs)
                    } else {
                        MacroStep("tap", nx1, ny1, nx1, ny1, holdMs, delayAfterMs)
                    }
                    MacroRecorder.recordStep(step)
                    pill.text = "Done Demo (${MacroRecorder.activeStepCount()})"

                    // Pass gesture straight through without ever getting stuck FLAG_NOT_TOUCHABLE
                    scope.launch {
                        if (demoOverlay !== container || !container.isAttachedToWindow) return@launch
                        if (activePassthroughs.incrementAndGet() == 1) {
                            params.flags = baseFlags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                            runCatching { wm.updateViewLayout(container, params) }
                        }
                        try {
                            delay(16L)
                            if (isSwipe) {
                                dispatchSwipe(downX, downY, upX, upY, holdMs.coerceIn(90L, 1500L))
                            } else {
                                dispatchTap(downX, downY, holdMs.coerceIn(52L, 1200L))
                            }
                            delay(24L)
                        } finally {
                            if (activePassthroughs.decrementAndGet() <= 0 &&
                                demoOverlay === container && container.isAttachedToWindow
                            ) {
                                activePassthroughs.set(0)
                                params.flags = baseFlags
                                runCatching { wm.updateViewLayout(container, params) }
                            }
                        }
                    }
                    true
                }
                else -> false
            }
        }

        try {
            wm.addView(container, params)
            demoOverlay = container
            demoParams = params
            setStatus("Recording…", running = false)
            ChatStore.add(ChatRole.SYSTEM, "Demo recording started for \"$name\" — tap/swipe on the game, then press Done Demo.", tag = "Macro")
        } catch (e: Exception) {
            MacroRecorder.cancelRecording()
            demoPillView = null
            ChatStore.add(ChatRole.ERROR, "Demo overlay failed: ${e.message ?: "window error"}")
        }
    }

    /** Stops active Demo Pad recording, removes overlay, persists macro, and returns it. */
    fun stopDemoRecording(): SavedMacro? {
        removeDemoOverlay()
        val saved = MacroRecorder.stopAndSave(this)
        if (saved != null) {
            ChatStore.add(ChatRole.SYSTEM, "Saved ${MacroRecorder.formatForPrompt(saved)}", tag = "Macro")
            setStatus("Saved demo", running = false)
        }
        return saved
    }

    private fun removeDemoOverlay() {
        demoOverlay?.let { if (::wm.isInitialized) runCatching { wm.removeViewImmediate(it) } }
        demoOverlay = null
        demoParams = null
        demoPillView = null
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
