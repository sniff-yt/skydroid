package com.skydroid.agent

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import android.widget.GridLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import kotlin.math.hypot
import kotlin.random.Random

/**
 * Built-in Material 3 Expressive Co-Play Arcade so the user can ACTUALLY play games WITH
 * SkyDroid Buddy right away — zero setup required!
 * 1) Tic-Tac-Toe vs Buddy (Smart Minimax OR real live Cloud AI)
 * 2) Target Speed Race (Human vs Buddy using live Reflex or real Cloud Vision!)
 */
class PlayArenaActivity : AppCompatActivity() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val aiClient = AiClient()
    private val handler = Handler(Looper.getMainLooper())

    private lateinit var buddy: SkyDroidBuddyView
    private lateinit var tvArenaStatus: TextView
    private lateinit var btnTabTtt: TextView
    private lateinit var btnTabRace: TextView
    private lateinit var panelTtt: LinearLayout
    private lateinit var panelRace: LinearLayout

    // Tic-Tac-Toe state
    private val board = IntArray(9) // 0=empty, 1=You (X), 2=Buddy (O)
    private val cells = arrayOfNulls<TextView>(9)
    private lateinit var tvScoreTtt: TextView
    private lateinit var chipTttBrain: TextView
    private var tttActive = true
    private var tttUseCloudAi = false
    private var tttThinking = false
    private var tttWins = 0
    private var tttLosses = 0
    private var tttDraws = 0

    // Target Speed Race state
    private lateinit var tvRaceScore: TextView
    private lateinit var chipRaceMode: TextView
    private lateinit var btnRaceStart: TextView
    private lateinit var humanArena: ArenaPadView
    private lateinit var aiArena: ArenaPadView
    private var raceUseCloudVision = false
    private var raceRunning = false
    private var raceRound = 0
    private val totalRounds = 8
    private var humanScore = 0
    private var aiScore = 0
    private var roundResolved = false
    private var roundJob: Job? = null
    private var tttJob: Job? = null
    private var buddyRaceJob: Job? = null
    private var raceGen = 0
    private var roundStartMs = 0L

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        setContentView(buildRootView())
    }

    override fun onDestroy() {
        roundJob?.cancel()
        tttJob?.cancel()
        buddyRaceJob?.cancel()
        handler.removeCallbacksAndMessages(null)
        scope.cancel()
        super.onDestroy()
    }

    private fun dp(v: Int): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), resources.displayMetrics).toInt()

    private fun c(id: Int): Int = ContextCompat.getColor(this, id)

    private fun pill(bgColor: Int, radiusDp: Int = 999, strokeColor: Int = 0): GradientDrawable =
        GradientDrawable().apply {
            setColor(bgColor)
            cornerRadius = dp(radiusDp).toFloat()
            if (strokeColor != 0) setStroke(1, strokeColor)
        }

    private fun buildRootView(): View {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(c(R.color.md_surface))
        }
        val side = dp(16)
        ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val top = insets.getInsets(WindowInsetsCompat.Type.statusBars() or WindowInsetsCompat.Type.displayCutout()).top
            val bot = insets.getInsets(WindowInsetsCompat.Type.navigationBars()).bottom
            v.setPadding(side, top + dp(8), side, bot + dp(12))
            insets
        }

        // Header with Back + Cute animated Buddy + Live Status
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(4), 0, dp(10))
        }

        val btnBack = TextView(this).apply {
            text = "‹"
            textSize = 26f
            setTextColor(c(R.color.md_on_surface))
            gravity = Gravity.CENTER
            background = pill(c(R.color.md_surface_container_high))
            layoutParams = LinearLayout.LayoutParams(dp(42), dp(42))
            TouchFeedback.attach(this, 0.9f)
            setOnClickListener { finish() }
        }

        buddy = SkyDroidBuddyView(this).apply {
            mood = BuddyMood.HAPPY
            layoutParams = LinearLayout.LayoutParams(dp(48), dp(48)).apply { marginStart = dp(10) }
        }

        val titleCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(10) }
        }
        val title = TextView(this).apply {
            text = "Play with Buddy"
            textSize = 18f
            setTextColor(c(R.color.md_on_surface))
            typeface = android.graphics.Typeface.DEFAULT_BOLD
        }
        tvArenaStatus = TextView(this).apply {
            text = "Pick a game and beat Buddy!"
            textSize = 12f
            setTextColor(c(R.color.md_on_surface_variant))
        }
        titleCol.addView(title)
        titleCol.addView(tvArenaStatus)

        header.addView(btnBack)
        header.addView(buddy)
        header.addView(titleCol)
        root.addView(header)

        // Mode switcher pill
        val tabs = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            background = pill(c(R.color.md_surface_container))
            setPadding(dp(4), dp(4), dp(4), dp(4))
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(46))
        }
        btnTabTtt = TextView(this).apply {
            text = "Tic-Tac-Toe"
            textSize = 13.5f
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f)
            TouchFeedback.attach(this, 0.95f)
            setOnClickListener { selectArenaTab(0) }
        }
        btnTabRace = TextView(this).apply {
            text = "Speed Race"
            textSize = 13.5f
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f)
            TouchFeedback.attach(this, 0.95f)
            setOnClickListener { selectArenaTab(1) }
        }
        tabs.addView(btnTabTtt)
        tabs.addView(btnTabRace)
        root.addView(tabs)

        panelTtt = buildTttPanel()
        panelRace = buildRacePanel()
        root.addView(panelTtt, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f).apply { topMargin = dp(12) })
        root.addView(panelRace, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f).apply { topMargin = dp(12) })

        selectArenaTab(0)
        return root
    }

    private fun selectArenaTab(tab: Int) {
        panelTtt.visibility = if (tab == 0) View.VISIBLE else View.GONE
        panelRace.visibility = if (tab == 1) View.VISIBLE else View.GONE
        btnTabTtt.background = if (tab == 0) pill(c(R.color.md_primary)) else null
        btnTabTtt.setTextColor(if (tab == 0) c(R.color.md_on_primary) else c(R.color.md_on_surface_variant))
        btnTabRace.background = if (tab == 1) pill(c(R.color.md_primary)) else null
        btnTabRace.setTextColor(if (tab == 1) c(R.color.md_on_primary) else c(R.color.md_on_surface_variant))
        if (tab == 0) {
            raceRunning = false
            roundJob?.cancel()
            tvArenaStatus.text = if (tttActive) "Your turn (X)!" else "Tap New Game to play again"
            buddy.mood = BuddyMood.IDLE
        } else {
            tvArenaStatus.text = "Tap Start Race to compete against Buddy!"
            buddy.mood = BuddyMood.GAME
        }
    }

    // ====================== GAME 1: TIC-TAC-TOE ======================

    private fun buildTttPanel(): LinearLayout {
        val wrap = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
        }

        val topRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        }
        tvScoreTtt = TextView(this).apply {
            text = "You 0  ·  Draw 0  ·  Buddy 0"
            textSize = 13f
            setTextColor(c(R.color.md_on_surface))
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        chipTttBrain = TextView(this).apply {
            text = "Brain: Smart"
            textSize = 11.5f
            setTextColor(c(R.color.md_on_primary_container))
            setPadding(dp(12), dp(6), dp(12), dp(6))
            background = pill(c(R.color.md_primary_container))
            TouchFeedback.attach(this, 0.92f)
            setOnClickListener {
                tttUseCloudAi = !tttUseCloudAi
                text = if (tttUseCloudAi) "Brain: Cloud AI" else "Brain: Smart"
                background = pill(c(if (tttUseCloudAi) R.color.md_tertiary_container else R.color.md_primary_container))
                setTextColor(c(if (tttUseCloudAi) R.color.md_on_tertiary_container else R.color.md_on_primary_container))
            }
        }
        topRow.addView(tvScoreTtt)
        topRow.addView(chipTttBrain)
        wrap.addView(topRow)

        val gridCard = FrameLayout(this).apply {
            background = pill(c(R.color.md_surface_container_low), 26, c(R.color.md_outline_variant))
            setPadding(dp(12), dp(12), dp(12), dp(12))
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(18) }
        }
        val grid = GridLayout(this).apply {
            columnCount = 3
            rowCount = 3
            layoutParams = FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, dp(310))
        }
        for (i in 0 until 9) {
            val cell = TextView(this).apply {
                text = ""
                textSize = 44f
                typeface = android.graphics.Typeface.DEFAULT_BOLD
                gravity = Gravity.CENTER
                background = pill(c(R.color.md_surface_container_high), 20)
                val lp = GridLayout.LayoutParams().apply {
                    width = 0
                    height = 0
                    columnSpec = GridLayout.spec(i % 3, 1f)
                    rowSpec = GridLayout.spec(i / 3, 1f)
                    setMargins(dp(5), dp(5), dp(5), dp(5))
                }
                layoutParams = lp
                TouchFeedback.attach(this, 0.92f)
                setOnClickListener { onHumanTttMove(i) }
            }
            cells[i] = cell
            grid.addView(cell)
        }
        gridCard.addView(grid)
        wrap.addView(gridCard)

        val btnReset = TextView(this).apply {
            text = "New Game"
            textSize = 14f
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            setTextColor(c(R.color.md_on_primary))
            gravity = Gravity.CENTER
            background = pill(c(R.color.md_primary))
            setPadding(dp(28), dp(12), dp(28), dp(12))
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(20) }
            TouchFeedback.attach(this, 0.94f)
            setOnClickListener { resetTtt() }
        }
        wrap.addView(btnReset)
        return wrap
    }

    private fun resetTtt() {
        tttJob?.cancel()
        board.fill(0)
        tttActive = true
        tttThinking = false
        for (i in 0 until 9) {
            cells[i]?.apply {
                text = ""
                background = pill(c(R.color.md_surface_container_high), 20)
            }
        }
        buddy.mood = BuddyMood.IDLE
        tvArenaStatus.text = "Your turn (X)!"
    }

    private fun onHumanTttMove(idx: Int) {
        if (!tttActive || tttThinking || board[idx] != 0) return
        placeMark(idx, 1)
        if (checkEndTtt()) return

        tttThinking = true
        buddy.mood = BuddyMood.THINKING
        val boardSnap = board.copyOf()
        tvArenaStatus.text = if (tttUseCloudAi) "Buddy is thinking (Cloud AI)…" else "Buddy is thinking…"

        tttJob?.cancel()
        tttJob = scope.launch {
            val (move, tag) = if (tttUseCloudAi) {
                val t0 = System.currentTimeMillis()
                val aiMove = withContext(Dispatchers.IO) { askCloudTttMove(boardSnap) }
                if (aiMove != null && board[aiMove] == 0) {
                    aiMove to "Cloud AI ${System.currentTimeMillis() - t0}ms"
                } else {
                    delay(180L)
                    bestMinimaxMove() to "Smart fallback"
                }
            } else {
                delay(220L)
                bestMinimaxMove() to "Smart"
            }
            tttThinking = false
            if (!tttActive || move !in 0..8 || board[move] != 0) return@launch
            placeMark(move, 2)
            if (!checkEndTtt()) {
                buddy.mood = BuddyMood.GAME
                tvArenaStatus.text = "Your turn (X)!  ·  Buddy used $tag"
            }
        }
    }

    private fun askCloudTttMove(boardSnap: IntArray): Int? = runCatching {
        val bStr = boardSnap.mapIndexed { i, v ->
            when (v) { 1 -> "X"; 2 -> "O"; else -> (i + 1).toString() }
        }.chunked(3).joinToString("/") { it.joinToString(",") }
        val (reply, _) = aiClient.chat(
            this,
            "Tic-Tac-Toe board (you are O, human is X, empty squares are numbers 1-9): $bStr. Pick the single best winning/blocking square number. Reply with ONLY one digit 1-9."
        )
        val digit = Regex("[1-9]").find(reply)?.value?.toIntOrNull() ?: return null
        (digit - 1).takeIf { it in 0..8 && boardSnap[it] == 0 }
    }.getOrNull()

    private fun placeMark(idx: Int, player: Int) {
        board[idx] = player
        cells[idx]?.apply {
            text = if (player == 1) "X" else "O"
            setTextColor(c(if (player == 1) R.color.md_primary else R.color.md_secondary))
            scaleX = 0.6f
            scaleY = 0.6f
            animate().scaleX(1f).scaleY(1f).setDuration(150L).start()
        }
    }

    private fun winnerLine(): IntArray? {
        val lines = arrayOf(
            intArrayOf(0, 1, 2), intArrayOf(3, 4, 5), intArrayOf(6, 7, 8),
            intArrayOf(0, 3, 6), intArrayOf(1, 4, 7), intArrayOf(2, 5, 8),
            intArrayOf(0, 4, 8), intArrayOf(2, 4, 6)
        )
        for (l in lines) {
            if (board[l[0]] != 0 && board[l[0]] == board[l[1]] && board[l[1]] == board[l[2]]) return l
        }
        return null
    }

    private fun checkEndTtt(): Boolean {
        val line = winnerLine()
        if (line != null) {
            tttActive = false
            val who = board[line[0]]
            val winColor = c(if (who == 1) R.color.md_primary_container else R.color.md_secondary_container)
            line.forEach { cells[it]?.background = pill(winColor, 20) }
            if (who == 1) {
                tttWins++
                buddy.mood = BuddyMood.ERROR
                tvArenaStatus.text = "You beat Buddy!! GG"
            } else {
                tttLosses++
                buddy.mood = BuddyMood.HAPPY
                tvArenaStatus.text = "Buddy wins! Rematch?"
            }
            tvScoreTtt.text = "You $tttWins  ·  Draw $tttDraws  ·  Buddy $tttLosses"
            return true
        }
        if (board.all { it != 0 }) {
            tttActive = false
            tttDraws++
            buddy.mood = BuddyMood.IDLE
            tvArenaStatus.text = "Draw! Tight match."
            tvScoreTtt.text = "You $tttWins  ·  Draw $tttDraws  ·  Buddy $tttLosses"
            return true
        }
        return false
    }

    private fun bestMinimaxMove(): Int {
        var bestScore = Int.MIN_VALUE
        var bestIdx = board.indexOfFirst { it == 0 }.coerceAtLeast(0)
        for (i in 0 until 9) {
            if (board[i] == 0) {
                board[i] = 2
                val score = minimax(isMax = false)
                board[i] = 0
                if (score > bestScore) {
                    bestScore = score
                    bestIdx = i
                }
            }
        }
        return bestIdx
    }

    private fun minimax(isMax: Boolean): Int {
        winnerLine()?.let { return if (board[it[0]] == 2) 10 else -10 }
        if (board.all { it != 0 }) return 0
        var best = if (isMax) Int.MIN_VALUE else Int.MAX_VALUE
        for (i in 0 until 9) {
            if (board[i] == 0) {
                board[i] = if (isMax) 2 else 1
                val s = minimax(!isMax)
                board[i] = 0
                best = if (isMax) maxOf(best, s) else minOf(best, s)
            }
        }
        return best
    }

    // ====================== GAME 2: HUMAN VS AI SPEED RACE ======================

    private fun buildRacePanel(): LinearLayout {
        val wrap = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

        val top = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        tvRaceScore = TextView(this).apply {
            text = "You 0  ·  Buddy 0  (0/$totalRounds)"
            textSize = 13f
            setTextColor(c(R.color.md_on_surface))
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        chipRaceMode = TextView(this).apply {
            text = "AI: Vision"
            textSize = 11.5f
            setTextColor(c(R.color.md_on_tertiary_container))
            setPadding(dp(12), dp(6), dp(12), dp(6))
            background = pill(c(R.color.md_tertiary_container))
            TouchFeedback.attach(this, 0.92f)
            setOnClickListener {
                raceUseCloudVision = !raceUseCloudVision
                text = if (raceUseCloudVision) "AI: Cloud Vision" else "AI: Reflex"
            }
        }
        raceUseCloudVision = true
        chipRaceMode.text = "AI: Cloud Vision"
        top.addView(tvRaceScore)
        top.addView(chipRaceMode)
        wrap.addView(top)

        humanArena = ArenaPadView(this, "YOU — TAP THE TARGET!", Color.parseColor("#4E8DF5")) { nx, ny ->
            if (!raceRunning || roundResolved || !humanArena.hasTarget) return@ArenaPadView
            if (hypot((nx - humanArena.tx).toDouble(), (ny - humanArena.ty).toDouble()) <= 140.0) {
                roundResolved = true
                humanScore++
                val ms = System.currentTimeMillis() - roundStartMs
                humanArena.clearWithRipple(nx, ny, true)
                aiArena.clearTarget()
                buddy.mood = BuddyMood.ERROR
                tvArenaStatus.text = "YOU HIT FIRST! ${ms}ms"
                updateRaceScore()
                scheduleNextRound()
            }
        }
        aiArena = ArenaPadView(this, "BUDDY AI ARENA", Color.parseColor("#FF5252")) { _, _ -> }

        wrap.addView(humanArena, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f).apply { topMargin = dp(10) })
        wrap.addView(aiArena, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f).apply { topMargin = dp(10) })

        btnRaceStart = TextView(this).apply {
            text = "Start 8-Round Race"
            textSize = 14f
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            setTextColor(c(R.color.md_on_primary))
            gravity = Gravity.CENTER
            background = pill(c(R.color.md_primary))
            setPadding(dp(24), dp(12), dp(24), dp(12))
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(10) }
            TouchFeedback.attach(this, 0.96f)
            setOnClickListener { startRace() }
        }
        wrap.addView(btnRaceStart)
        return wrap
    }

    private fun startRace() {
        raceGen++
        buddyRaceJob?.cancel()
        roundJob?.cancel()
        raceRunning = true
        raceRound = 0
        humanScore = 0
        aiScore = 0
        btnRaceStart.text = "Restart Race"
        updateRaceScore()
        scheduleNextRound(delayMs = 500L)
    }

    private fun updateRaceScore() {
        tvRaceScore.text = "You $humanScore  ·  Buddy $aiScore  ($raceRound/$totalRounds)"
    }

    private fun scheduleNextRound(delayMs: Long = 950L) {
        roundJob?.cancel()
        val myGen = raceGen
        roundJob = scope.launch {
            delay(delayMs)
            if (!raceRunning || myGen != raceGen) return@launch
            if (raceRound >= totalRounds) {
                raceRunning = false
                humanArena.clearTarget()
                aiArena.clearTarget()
                val msg = when {
                    humanScore > aiScore -> "YOU WON $humanScore-$aiScore!!"
                    aiScore > humanScore -> "BUDDY WON $aiScore-$humanScore!!"
                    else -> "TIE $humanScore-$aiScore!!"
                }
                buddy.mood = if (aiScore >= humanScore) BuddyMood.HAPPY else BuddyMood.ERROR
                tvArenaStatus.text = msg
                btnRaceStart.text = "Play Again"
                return@launch
            }
            raceRound++
            roundResolved = false
            val tx = Random.nextInt(180, 820).toFloat()
            val ty = Random.nextInt(250, 780).toFloat()
            humanArena.setTarget(tx, ty)
            aiArena.setTarget(tx, ty)
            roundStartMs = System.currentTimeMillis()
            buddy.mood = BuddyMood.GAME
            tvArenaStatus.text = "Round $raceRound — GO!"
            updateRaceScore()

            // Launch Buddy AI in parallel!
            launchBuddyRaceTurn(tx, ty, myGen)
        }
    }

    private fun launchBuddyRaceTurn(trueTx: Float, trueTy: Float, myGen: Int) {
        val myRound = raceRound
        buddyRaceJob?.cancel()
        buddyRaceJob = scope.launch {
            val useVisionNow = raceUseCloudVision && Prefs.getProvider(this@PlayArenaActivity) != ProviderType.PHONE_LOCAL
            val (pred, label) = if (useVisionNow) {
                val frame = runCatching { aiArena.renderSnapshotJpeg(240, 160) }.getOrNull()
                val res = if (frame != null) withContext(Dispatchers.IO) {
                    runCatching {
                        val batch = aiClient.nextActions(
                            this@PlayArenaActivity,
                            gameMode = true,
                            goal = "Tap the exact center of the bright red circle.",
                            jpegBytes = frame,
                            history = emptyList(),
                            uiHints = "",
                            extraNote = "",
                            activeApp = packageName
                        )
                        val act = batch.actions.first()
                        (act.x to act.y) to "${batch.modelUsed} ${batch.latencyMs}ms"
                    }.getOrNull()
                } else null
                if (res != null) res else {
                    val ref = runCatching { aiArena.runReflexTarget() }.getOrNull()
                    val limitNote = AiClient.activeCooldownSummary()?.let { " · $it" }.orEmpty()
                    (ref ?: (trueTx to trueTy)) to "Reflex fallback$limitNote"
                }
            } else {
                delay(Random.nextLong(290L, 480L))
                val ref = runCatching { aiArena.runReflexTarget() }.getOrNull() ?: (trueTx to trueTy)
                ref to if (raceUseCloudVision) "Reflex (Local is text-only)" else "Reflex"
            }

            if (!raceRunning || roundResolved || myGen != raceGen || myRound != raceRound) return@launch
            val (px, py) = pred
            val dist = hypot((px - trueTx).toDouble(), (py - trueTy).toDouble())
            if (dist <= 150.0) {
                roundResolved = true
                aiScore++
                val ms = System.currentTimeMillis() - roundStartMs
                aiArena.clearWithRipple(px, py, true)
                humanArena.clearTarget()
                buddy.mood = BuddyMood.HAPPY
                tvArenaStatus.text = "BUDDY HIT! ${ms}ms ($label)"
                updateRaceScore()
                scheduleNextRound()
            } else {
                aiArena.showMiss(px, py)
                tvArenaStatus.text = "Buddy missed ($label) — your shot!"
            }
        }
    }

    private class ArenaPadView(
        context: android.content.Context,
        private val headerLabel: String,
        private val targetColor: Int,
        private val onTapNorm: (Float, Float) -> Unit
    ) : View(context) {
        private val d = resources.displayMetrics.density
        var hasTarget = false
            private set
        var tx = 500f
            private set
        var ty = 500f
            private set
        private var rippleX = -1f
        private var rippleY = -1f
        private var rippleOk = true
        private var rippleAlpha = 0
        private var clearRippleTask: Runnable? = null

        private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#101318") }
        private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            color = Color.parseColor("#343D4F")
            strokeWidth = 1.2f * d
        }
        private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#A3ABB8")
            textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 11.5f, resources.displayMetrics)
            isFakeBoldText = true
        }
        private val targetPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = targetColor }
        private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.STROKE
            strokeWidth = 2f * d
        }
        private val rect = RectF()

        fun setTarget(nx: Float, ny: Float) {
            clearRippleTask?.let { removeCallbacks(it) }
            tx = nx; ty = ny; hasTarget = true; rippleAlpha = 0; invalidate()
        }

        fun clearTarget() {
            hasTarget = false; invalidate()
        }

        fun clearWithRipple(nx: Float, ny: Float, ok: Boolean) {
            hasTarget = false; rippleX = nx; rippleY = ny; rippleOk = ok; rippleAlpha = 255; invalidate()
            clearRippleTask?.let { removeCallbacks(it) }
            val r = Runnable { rippleAlpha = 0; invalidate() }
            clearRippleTask = r
            postDelayed(r, 280L)
        }

        fun showMiss(nx: Float, ny: Float) {
            rippleX = nx; rippleY = ny; rippleOk = false; rippleAlpha = 255; invalidate()
            clearRippleTask?.let { removeCallbacks(it) }
            val r = Runnable { rippleAlpha = 0; invalidate() }
            clearRippleTask = r
            postDelayed(r, 260L)
        }

        fun renderSnapshotJpeg(w: Int, h: Int): ByteArray {
            val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            return try {
                val cv = Canvas(bmp)
                cv.drawColor(Color.parseColor("#101318"))
                if (hasTarget) {
                    val px = tx / 1000f * w
                    val py = ty / 1000f * h
                    cv.drawCircle(px, py, minOf(w, h) * 0.11f, targetPaint)
                }
                val out = ByteArrayOutputStream()
                bmp.compress(Bitmap.CompressFormat.JPEG, 70, out)
                out.toByteArray()
            } finally {
                if (!bmp.isRecycled) bmp.recycle()
            }
        }

        fun runReflexTarget(): Pair<Float, Float>? {
            val bmp = Bitmap.createBitmap(180, 120, Bitmap.Config.ARGB_8888)
            return try {
                val cv = Canvas(bmp)
                cv.drawColor(Color.parseColor("#101318"))
                if (hasTarget) {
                    cv.drawCircle(tx / 1000f * 180f, ty / 1000f * 120f, 14f, targetPaint)
                }
                ReflexTracker.findBrightTarget(bmp)
            } finally {
                if (!bmp.isRecycled) bmp.recycle()
            }
        }

        override fun onDraw(canvas: Canvas) {
            val rad = 22f * d
            val inset = 1f * d
            rect.set(inset, inset, width - inset, height - inset)
            canvas.drawRoundRect(rect, rad, rad, bgPaint)
            canvas.drawRoundRect(rect, rad, rad, borderPaint)
            canvas.drawText(headerLabel, 14f * d, 22f * d, labelPaint)
            if (hasTarget) {
                val px = tx / 1000f * width
                val py = ty / 1000f * height
                val r = minOf(width, height) * 0.12f
                canvas.drawCircle(px, py, r, targetPaint)
                canvas.drawCircle(px, py, r * 0.45f, ringPaint)
            }
            if (rippleAlpha > 0 && rippleX >= 0f) {
                ringPaint.color = if (rippleOk) Color.parseColor("#34C77B") else Color.parseColor("#FF6B6B")
                canvas.drawCircle(rippleX / 1000f * width, rippleY / 1000f * height, 18f * d, ringPaint)
                ringPaint.color = Color.WHITE
            }
        }

        override fun onTouchEvent(event: MotionEvent): Boolean {
            if (event.actionMasked == MotionEvent.ACTION_DOWN && width > 0 && height > 0) {
                val nx = (event.x / width * 1000f).coerceIn(0f, 1000f)
                val ny = (event.y / height * 1000f).coerceIn(0f, 1000f)
                onTapNorm(nx, ny)
                return true
            }
            return super.onTouchEvent(event)
        }
    }
}
