package com.skydroid.agent

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.util.TypedValue
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.button.MaterialButton
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.progressindicator.LinearProgressIndicator
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : AppCompatActivity() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val ollama = OllamaClient()
    private val chatAdapter = ChatAdapter()

    private lateinit var rootLayout: LinearLayout
    private lateinit var statusDotHeader: View
    private lateinit var tvSubtitle: TextView
    private lateinit var btnToggleIsland: MaterialButton
    private lateinit var btnTabChat: TextView
    private lateinit var btnTabSetup: TextView
    private lateinit var panelChat: LinearLayout
    private lateinit var panelSetup: View

    private lateinit var rvChat: RecyclerView
    private lateinit var chatEmptyBox: LinearLayout
    private lateinit var chipTestAi: MaterialButton
    private lateinit var chipDemoSettings: MaterialButton
    private lateinit var chipRunMode: TextView
    private lateinit var chipQuickTest: TextView
    private lateinit var chipClear: TextView
    private lateinit var etChatInput: EditText
    private lateinit var btnChatSend: MaterialButton

    private lateinit var tvAccessStatus: TextView
    private lateinit var tvVpsStatus: TextView
    private lateinit var pbAi: LinearProgressIndicator
    private lateinit var btnEnableAccess: MaterialButton
    private lateinit var btnAutoConfig: MaterialButton
    private lateinit var btnModeApp: TextView
    private lateinit var btnModeGame: TextView
    private lateinit var swUnlimited: MaterialSwitch
    private lateinit var etVpsUrl: EditText
    private lateinit var etModel: EditText
    private lateinit var spKeylessModel: Spinner
    private lateinit var tvModelNote: TextView
    private lateinit var btnPullModel: MaterialButton
    private lateinit var etThreads: EditText
    private lateinit var etMaxSteps: EditText
    private lateinit var spSpeed: Spinner

    private val speeds = listOf("fast", "balanced", "deliberate")
    private val speedLabels = listOf("Fast", "Balanced", "Deliberate")
    private var modelSpinnerReady = false
    private var aiReady = false
    private var autoCheckedOnce = false
    private var sendAsAgent = false
    private var onChatTab = true

    private val chatListener: (List<ChatMessage>) -> Unit = { list ->
        chatAdapter.submit(list)
        chatEmptyBox.visibility = if (list.isEmpty()) View.VISIBLE else View.GONE
        if (list.isNotEmpty()) {
            rvChat.scrollToPosition(list.size - 1)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // True edge-to-edge with explicit insets so status bar / Origin Island NEVER blocks touches!
        WindowCompat.setDecorFitsSystemWindows(window, false)
        setContentView(R.layout.activity_main)

        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.POST_NOTIFICATIONS), 101)
        }

        rootLayout = findViewById(R.id.rootLayout)
        val sidePad = dp(16)
        ViewCompat.setOnApplyWindowInsetsListener(rootLayout) { v, insets ->
            val topBars = insets.getInsets(WindowInsetsCompat.Type.statusBars() or WindowInsetsCompat.Type.displayCutout())
            val nav = insets.getInsets(WindowInsetsCompat.Type.navigationBars())
            val ime = insets.getInsets(WindowInsetsCompat.Type.ime())
            val bottom = maxOf(nav.bottom, ime.bottom)
            v.setPadding(sidePad, topBars.top, sidePad, bottom)
            insets
        }

        statusDotHeader = findViewById(R.id.statusDotHeader)
        tvSubtitle = findViewById(R.id.tvSubtitle)
        btnToggleIsland = findViewById(R.id.btnToggleIsland)
        btnTabChat = findViewById(R.id.btnTabChat)
        btnTabSetup = findViewById(R.id.btnTabSetup)
        panelChat = findViewById(R.id.panelChat)
        panelSetup = findViewById(R.id.panelSetup)

        rvChat = findViewById(R.id.rvChat)
        chatEmptyBox = findViewById(R.id.chatEmptyBox)
        chipTestAi = findViewById(R.id.chipTestAi)
        chipDemoSettings = findViewById(R.id.chipDemoSettings)
        chipRunMode = findViewById(R.id.chipRunMode)
        chipQuickTest = findViewById(R.id.chipQuickTest)
        chipClear = findViewById(R.id.chipClear)
        etChatInput = findViewById(R.id.etChatInput)
        btnChatSend = findViewById(R.id.btnChatSend)

        tvAccessStatus = findViewById(R.id.tvAccessStatus)
        tvVpsStatus = findViewById(R.id.tvVpsStatus)
        pbAi = findViewById(R.id.pbAi)
        btnEnableAccess = findViewById(R.id.btnEnableAccess)
        btnAutoConfig = findViewById(R.id.btnAutoConfig)
        btnModeApp = findViewById(R.id.btnModeApp)
        btnModeGame = findViewById(R.id.btnModeGame)
        swUnlimited = findViewById(R.id.swUnlimited)
        etVpsUrl = findViewById(R.id.etVpsUrl)
        etModel = findViewById(R.id.etModel)
        spKeylessModel = findViewById(R.id.spKeylessModel)
        tvModelNote = findViewById(R.id.tvModelNote)
        btnPullModel = findViewById(R.id.btnPullModel)
        etThreads = findViewById(R.id.etThreads)
        etMaxSteps = findViewById(R.id.etMaxSteps)
        spSpeed = findViewById(R.id.spSpeed)

        rvChat.layoutManager = LinearLayoutManager(this).apply { stackFromEnd = true }
        rvChat.adapter = chatAdapter

        spSpeed.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, speedLabels)
        val savedModel = Prefs.getModel(this)
        spKeylessModel.adapter = ArrayAdapter(
            this,
            android.R.layout.simple_spinner_dropdown_item,
            KeylessModels.ALL.map { it.displayName() }
        )
        val initialIdx = KeylessModels.ALL.indexOfFirst { it.id.equals(savedModel, ignoreCase = true) }
        if (initialIdx >= 0) {
            spKeylessModel.setSelection(initialIdx)
            tvModelNote.text = KeylessModels.ALL[initialIdx].note
        } else {
            tvModelNote.text = "Custom tag · $savedModel"
        }
        spKeylessModel.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, pos: Int, id: Long) {
                if (!modelSpinnerReady) {
                    modelSpinnerReady = true
                    return
                }
                val chosen = KeylessModels.ALL[pos]
                etModel.setText(chosen.id)
                tvModelNote.text = if (!chosen.supportsVision && Prefs.isGameMode(this@MainActivity)) {
                    "${chosen.note} (text-only: best for App mode)"
                } else {
                    chosen.note
                }
                saveFields()
            }
            override fun onNothingSelected(parent: AdapterView<*>?) = Unit
        }
        btnPullModel.setOnClickListener {
            pulse(it)
            saveFields()
            runAutoConfigure(autoPull = true, exactPreferred = true)
        }

        etVpsUrl.setText(Prefs.getVpsUrl(this))
        etModel.setText(savedModel)
        etThreads.setText(Prefs.getThreads(this).toString())
        spSpeed.setSelection(speeds.indexOf(Prefs.getSpeed(this)).coerceAtLeast(0))

        val savedSteps = Prefs.getMaxSteps(this)
        swUnlimited.isChecked = savedSteps == 0
        etMaxSteps.visibility = if (savedSteps == 0) View.GONE else View.VISIBLE
        if (savedSteps > 0) etMaxSteps.setText(savedSteps.toString())

        // Attach tab click listeners FIRST, then apply initial tab state cleanly
        btnTabChat.setOnClickListener {
            it.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            selectTab(showChat = true)
        }
        btnTabSetup.setOnClickListener {
            it.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            selectTab(showChat = false)
        }

        btnModeApp.setOnClickListener {
            it.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            Prefs.setGameMode(this, false)
            SkyDroidAccessibilityService.instance?.syncModeFromPrefs()
            refreshUI()
        }
        btnModeGame.setOnClickListener {
            it.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            Prefs.setGameMode(this, true)
            SkyDroidAccessibilityService.instance?.syncModeFromPrefs()
            refreshUI()
        }

        swUnlimited.setOnCheckedChangeListener { _, checked ->
            etMaxSteps.visibility = if (checked) View.GONE else View.VISIBLE
            saveFields()
        }

        btnEnableAccess.setOnClickListener {
            pulse(it)
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }

        btnAutoConfig.setOnClickListener {
            pulse(it)
            saveFields()
            runAutoConfigure(autoPull = true)
        }

        btnToggleIsland.setOnClickListener {
            pulse(it)
            saveFields()
            val svc = SkyDroidAccessibilityService.instance
            if (svc == null) {
                Toast.makeText(this, "Turn on SkyDroid in Accessibility first", Toast.LENGTH_SHORT).show()
                selectTab(showChat = false)
                startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                return@setOnClickListener
            }
            if (svc.isOverlayShowing()) {
                svc.stopAgent("Bar hidden")
                svc.hideOverlay()
                refreshUI()
            } else {
                svc.showOverlay(startExpanded = false)
                ChatStore.add(ChatRole.SYSTEM, "Quick bar + live notification reply active.")
                selectTab(showChat = true)
                moveTaskToBack(true)
            }
        }

        val pingAction = View.OnClickListener {
            pulse(it)
            selectTab(showChat = true)
            sendChatPrompt("Reply in 4 words: SkyDroid AI is working!")
        }
        chipTestAi.setOnClickListener(pingAction)
        chipQuickTest.setOnClickListener(pingAction)

        chipDemoSettings.setOnClickListener {
            pulse(it)
            val svc = SkyDroidAccessibilityService.instance
            if (svc == null) {
                ChatStore.add(ChatRole.ERROR, "Turn on Accessibility in Setup first to control apps.")
                selectTab(showChat = false)
                return@setOnClickListener
            }
            svc.startAgent("Open Settings", fromIsland = false, goHomeIfInSelf = true)
        }

        chipRunMode.setOnClickListener {
            pulse(it)
            sendAsAgent = !sendAsAgent
            chipRunMode.text = if (sendAsAgent) "Mode: Agent" else "Mode: Chat"
            chipRunMode.setTextColor(
                ContextCompat.getColor(
                    this,
                    if (sendAsAgent) R.color.md_secondary else R.color.md_on_primary_container
                )
            )
            etChatInput.hint = if (sendAsAgent) "Command to run on screen…" else "Message AI…"
        }

        chipClear.setOnClickListener {
            pulse(it)
            ChatStore.clear()
        }

        btnChatSend.setOnClickListener {
            pulse(it)
            submitChatBar()
        }

        etChatInput.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEND || actionId == EditorInfo.IME_ACTION_DONE) {
                submitChatBar()
                true
            } else false
        }

        selectTab(showChat = Prefs.getVpsUrl(this).isNotEmpty())
        ChatStore.subscribe(chatListener)
    }

    override fun onResume() {
        super.onResume()
        refreshUI()
        if (!autoCheckedOnce && Prefs.getVpsUrl(this).isNotEmpty()) {
            autoCheckedOnce = true
            runAutoConfigure(autoPull = false)
        }
    }

    override fun onDestroy() {
        ChatStore.unsubscribe(chatListener)
        scope.cancel()
        super.onDestroy()
    }

    private fun dp(v: Int): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), resources.displayMetrics).toInt()

    private fun selectTab(showChat: Boolean) {
        onChatTab = showChat
        panelChat.visibility = if (showChat) View.VISIBLE else View.GONE
        panelSetup.visibility = if (showChat) View.GONE else View.VISIBLE
        refreshUI()
    }

    private fun pulse(v: View) {
        v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
        v.animate().scaleX(0.95f).scaleY(0.95f).setDuration(65).withEndAction {
            v.animate().scaleX(1f).scaleY(1f).setDuration(95).start()
        }.start()
    }

    private fun submitChatBar() {
        val text = etChatInput.text?.toString()?.trim().orEmpty()
        if (text.isEmpty()) return
        etChatInput.setText("")

        if (sendAsAgent) {
            val svc = SkyDroidAccessibilityService.instance
            if (svc == null) {
                ChatStore.add(ChatRole.ERROR, "Turn on Accessibility in Setup first.")
                return
            }
            svc.startAgent(text, fromIsland = false, goHomeIfInSelf = true)
        } else {
            sendChatPrompt(text)
        }
    }

    private fun sendChatPrompt(text: String) {
        val url = Prefs.getVpsUrl(this)
        if (url.isEmpty()) {
            ChatStore.add(ChatRole.ERROR, "No server URL saved. Open Setup and tap Connect.")
            selectTab(showChat = false)
            return
        }
        val model = Prefs.getModel(this)
        val threads = Prefs.getThreads(this)
        ChatStore.add(ChatRole.USER_APP, text, tag = "Chat")

        scope.launch {
            try {
                val (reply, ms) = withContext(Dispatchers.IO) {
                    ollama.chat(url, model, threads, text)
                }
                ChatStore.add(ChatRole.AI, reply, latencyMs = ms, tag = model)
                aiReady = true
                refreshUI()
            } catch (e: Exception) {
                ChatStore.add(ChatRole.ERROR, e.message ?: "Chat request failed")
                aiReady = false
                refreshUI()
            }
        }
    }

    private fun pillDrawable(color: Int): GradientDrawable = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(999).toFloat()
    }

    private fun refreshUI() {
        val accessOn = SkyDroidAccessibilityService.isEnabled()
        val islandOn = SkyDroidAccessibilityService.instance?.isOverlayShowing() == true
        val isGame = Prefs.isGameMode(this)

        val primary = ContextCompat.getColor(this, R.color.md_primary)
        val onPrimary = ContextCompat.getColor(this, R.color.md_on_primary)
        val muted = ContextCompat.getColor(this, R.color.md_on_surface_variant)
        val ok = ContextCompat.getColor(this, R.color.md_secondary)
        val warn = ContextCompat.getColor(this, R.color.md_warning)

        btnTabChat.background = if (onChatTab) pillDrawable(primary) else null
        btnTabChat.setTextColor(if (onChatTab) onPrimary else muted)
        btnTabSetup.background = if (!onChatTab) pillDrawable(primary) else null
        btnTabSetup.setTextColor(if (!onChatTab) onPrimary else muted)

        btnModeApp.background = if (!isGame) pillDrawable(primary) else null
        btnModeApp.setTextColor(if (!isGame) onPrimary else muted)
        btnModeGame.background = if (isGame) pillDrawable(primary) else null
        btnModeGame.setTextColor(if (isGame) onPrimary else muted)

        if (accessOn) {
            tvAccessStatus.text = "Connected"
            tvAccessStatus.setTextColor(ok)
            btnEnableAccess.text = "Manage"
        } else {
            tvAccessStatus.text = "Off · required for touch & screen"
            tvAccessStatus.setTextColor(warn)
            btnEnableAccess.text = "Open"
        }

        val dotColor = when {
            accessOn && aiReady -> ok
            aiReady || accessOn -> primary
            else -> warn
        }
        statusDotHeader.background = pillDrawable(dotColor)

        tvSubtitle.text = when {
            accessOn && aiReady -> if (isGame) "Game · Ready" else "Ready · ∞"
            aiReady -> "AI online · turn on Accessibility"
            accessOn -> "Accessibility on · connect AI"
            else -> "Setup needed"
        }
        btnToggleIsland.text = if (islandOn) "Hide bar" else "Start bar"
    }

    private fun saveFields() {
        val rawUrl = etVpsUrl.text?.toString().orEmpty()
        val model = etModel.text?.toString()?.trim().orEmpty().ifEmpty { Prefs.DEFAULT_MODEL }
        val speed = speeds.getOrElse(spSpeed.selectedItemPosition) { Prefs.DEFAULT_SPEED }
        val threads = etThreads.text?.toString()?.toIntOrNull() ?: Prefs.DEFAULT_THREADS
        val steps = if (swUnlimited.isChecked) 0 else (etMaxSteps.text?.toString()?.toIntOrNull() ?: 0)
        Prefs.save(this, rawUrl, model, speed, steps, threads, Prefs.isGameMode(this), false)
        etVpsUrl.setText(Prefs.getVpsUrl(this))
    }

    private fun runAutoConfigure(autoPull: Boolean, exactPreferred: Boolean = false) {
        val rawUrl = etVpsUrl.text?.toString().orEmpty().ifBlank { Prefs.getVpsUrl(this) }
        val preferred = etModel.text?.toString()?.trim().orEmpty().ifEmpty { Prefs.DEFAULT_MODEL }
        val threads = etThreads.text?.toString()?.toIntOrNull() ?: Prefs.DEFAULT_THREADS

        if (rawUrl.isBlank()) {
            tvVpsStatus.text = "Enter server address"
            return
        }

        pbAi.visibility = View.VISIBLE
        btnAutoConfig.isEnabled = false
        btnPullModel.isEnabled = false
        tvVpsStatus.text = if (exactPreferred) "Checking $preferred…" else "Connecting…"

        scope.launch {
            val res = withContext(Dispatchers.IO) {
                ollama.autoConfigure(rawUrl, preferred, threads, autoPull, exactPreferred) { step ->
                    scope.launch { tvVpsStatus.text = step }
                }
            }
            pbAi.visibility = View.GONE
            btnAutoConfig.isEnabled = true
            btnPullModel.isEnabled = true
            aiReady = res.ok

            if (res.ok) {
                Prefs.save(
                    this@MainActivity,
                    res.vpsUrl,
                    res.model,
                    Prefs.getSpeed(this@MainActivity),
                    Prefs.getMaxSteps(this@MainActivity),
                    threads,
                    Prefs.isGameMode(this@MainActivity),
                    false
                )
                etVpsUrl.setText(res.vpsUrl)
                etModel.setText(res.model)
                tvVpsStatus.setTextColor(ContextCompat.getColor(this@MainActivity, R.color.md_secondary))
                ChatStore.add(ChatRole.SYSTEM, "Connected · ${res.message}")
            } else {
                tvVpsStatus.setTextColor(ContextCompat.getColor(this@MainActivity, R.color.md_error))
                ChatStore.add(ChatRole.ERROR, "Connect failed: ${res.message}")
            }
            tvVpsStatus.text = res.message
            refreshUI()
        }
    }
}
