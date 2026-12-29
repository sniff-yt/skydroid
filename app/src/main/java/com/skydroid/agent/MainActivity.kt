package com.skydroid.agent

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.util.TypedValue
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.button.MaterialButton
import com.google.android.material.button.MaterialButtonToggleGroup
import com.google.android.material.chip.Chip
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.progressindicator.LinearProgressIndicator
import com.google.android.material.textfield.TextInputEditText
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

    private lateinit var tvSubtitle: TextView
    private lateinit var btnToggleIsland: MaterialButton
    private lateinit var tabGroup: MaterialButtonToggleGroup
    private lateinit var btnTabChat: MaterialButton
    private lateinit var btnTabSetup: MaterialButton
    private lateinit var panelChat: LinearLayout
    private lateinit var panelSetup: View

    private lateinit var rvChat: RecyclerView
    private lateinit var tvChatEmpty: TextView
    private lateinit var chipTestAi: Chip
    private lateinit var chipRunMode: Chip
    private lateinit var chipClear: Chip
    private lateinit var etChatInput: EditText
    private lateinit var btnChatSend: MaterialButton

    private lateinit var tvAccessStatus: TextView
    private lateinit var tvVpsStatus: TextView
    private lateinit var pbAi: LinearProgressIndicator
    private lateinit var btnEnableAccess: MaterialButton
    private lateinit var btnAutoConfig: MaterialButton
    private lateinit var modeGroup: MaterialButtonToggleGroup
    private lateinit var btnModeApp: MaterialButton
    private lateinit var btnModeGame: MaterialButton
    private lateinit var swUnlimited: MaterialSwitch
    private lateinit var etVpsUrl: TextInputEditText
    private lateinit var etModel: EditText
    private lateinit var etThreads: EditText
    private lateinit var etMaxSteps: EditText
    private lateinit var spSpeed: Spinner

    private val speeds = listOf("fast", "balanced", "deliberate")
    private val speedLabels = listOf("Fast", "Balanced", "Deliberate")
    private var aiReady = false
    private var autoCheckedOnce = false
    private var sendAsAgent = false

    private val chatListener: (List<ChatMessage>) -> Unit = { list ->
        chatAdapter.submit(list)
        tvChatEmpty.visibility = if (list.isEmpty()) View.VISIBLE else View.GONE
        if (list.isNotEmpty()) {
            rvChat.scrollToPosition(list.size - 1)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.POST_NOTIFICATIONS), 101)
        }

        tvSubtitle = findViewById(R.id.tvSubtitle)
        btnToggleIsland = findViewById(R.id.btnToggleIsland)
        tabGroup = findViewById(R.id.tabGroup)
        btnTabChat = findViewById(R.id.btnTabChat)
        btnTabSetup = findViewById(R.id.btnTabSetup)
        panelChat = findViewById(R.id.panelChat)
        panelSetup = findViewById(R.id.panelSetup)

        rvChat = findViewById(R.id.rvChat)
        tvChatEmpty = findViewById(R.id.tvChatEmpty)
        chipTestAi = findViewById(R.id.chipTestAi)
        chipRunMode = findViewById(R.id.chipRunMode)
        chipClear = findViewById(R.id.chipClear)
        etChatInput = findViewById(R.id.etChatInput)
        btnChatSend = findViewById(R.id.btnChatSend)

        tvAccessStatus = findViewById(R.id.tvAccessStatus)
        tvVpsStatus = findViewById(R.id.tvVpsStatus)
        pbAi = findViewById(R.id.pbAi)
        btnEnableAccess = findViewById(R.id.btnEnableAccess)
        btnAutoConfig = findViewById(R.id.btnAutoConfig)
        modeGroup = findViewById(R.id.modeGroup)
        btnModeApp = findViewById(R.id.btnModeApp)
        btnModeGame = findViewById(R.id.btnModeGame)
        swUnlimited = findViewById(R.id.swUnlimited)
        etVpsUrl = findViewById(R.id.etVpsUrl)
        etModel = findViewById(R.id.etModel)
        etThreads = findViewById(R.id.etThreads)
        etMaxSteps = findViewById(R.id.etMaxSteps)
        spSpeed = findViewById(R.id.spSpeed)

        // Pill background for chat composer
        etChatInput.background = GradientDrawable().apply {
            setColor(ContextCompat.getColor(this@MainActivity, R.color.md_surface_container_high))
            cornerRadius = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, 999f, resources.displayMetrics)
        }

        rvChat.layoutManager = LinearLayoutManager(this).apply { stackFromEnd = true }
        rvChat.adapter = chatAdapter

        spSpeed.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, speedLabels)
        etVpsUrl.setText(Prefs.getVpsUrl(this))
        etModel.setText(Prefs.getModel(this))
        etThreads.setText(Prefs.getThreads(this).toString())
        spSpeed.setSelection(speeds.indexOf(Prefs.getSpeed(this)).coerceAtLeast(0))

        val savedSteps = Prefs.getMaxSteps(this)
        swUnlimited.isChecked = savedSteps == 0
        etMaxSteps.visibility = if (savedSteps == 0) View.GONE else View.VISIBLE
        if (savedSteps > 0) etMaxSteps.setText(savedSteps.toString())

        modeGroup.check(if (Prefs.isGameMode(this)) R.id.btnModeGame else R.id.btnModeApp)

        // Start on Setup tab if no server configured yet, otherwise Chat tab
        if (Prefs.getVpsUrl(this).isEmpty()) {
            tabGroup.check(R.id.btnTabSetup)
        }

        tabGroup.addOnButtonCheckedListener { _, checkedId, isChecked ->
            if (!isChecked) return@addOnButtonCheckedListener
            val showChat = checkedId == R.id.btnTabChat
            panelChat.visibility = if (showChat) View.VISIBLE else View.GONE
            panelSetup.visibility = if (showChat) View.GONE else View.VISIBLE
            tabGroup.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            refreshUI()
        }

        modeGroup.addOnButtonCheckedListener { _, checkedId, isChecked ->
            if (!isChecked) return@addOnButtonCheckedListener
            Prefs.setGameMode(this, checkedId == R.id.btnModeGame)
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
                Toast.makeText(this, "Enable SkyDroid in Accessibility settings", Toast.LENGTH_SHORT).show()
                tabGroup.check(R.id.btnTabSetup)
                startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                return@setOnClickListener
            }
            if (svc.isOverlayShowing()) {
                svc.stopAgent("Island hidden")
                svc.hideOverlay()
                refreshUI()
            } else {
                svc.showOverlay(startExpanded = false)
                ChatStore.add(ChatRole.SYSTEM, "Origin/Dynamic Island pill docked under camera cutout.")
                tabGroup.check(R.id.btnTabChat)
                moveTaskToBack(true)
            }
        }

        chipTestAi.setOnClickListener {
            pulse(it)
            sendChatPrompt("Reply in 4 words: SkyDroid AI is working!")
        }

        chipRunMode.setOnClickListener {
            pulse(it)
            sendAsAgent = !sendAsAgent
            chipRunMode.text = if (sendAsAgent) "Send as: Agent" else "Send as: Chat"
            etChatInput.hint = if (sendAsAgent) "Command to run on screen…" else "Message AI directly…"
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

        ChatStore.subscribe(chatListener)
        refreshUI()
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

    private fun pulse(v: View) {
        v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
        v.animate().scaleX(0.94f).scaleY(0.94f).setDuration(75).withEndAction {
            v.animate().scaleX(1f).scaleY(1f).setDuration(110).start()
        }.start()
    }

    private fun submitChatBar() {
        val text = etChatInput.text?.toString()?.trim().orEmpty()
        if (text.isEmpty()) return
        etChatInput.setText("")

        if (sendAsAgent) {
            val svc = SkyDroidAccessibilityService.instance
            if (svc == null) {
                ChatStore.add(ChatRole.ERROR, "Enable SkyDroid Accessibility Service in Setup first.")
                return
            }
            svc.startAgent(text, fromIsland = false)
            moveTaskToBack(true)
        } else {
            sendChatPrompt(text)
        }
    }

    private fun sendChatPrompt(text: String) {
        val url = Prefs.getVpsUrl(this)
        if (url.isEmpty()) {
            ChatStore.add(ChatRole.ERROR, "No server URL saved yet. Go to Setup and tap Auto Connect.")
            tabGroup.check(R.id.btnTabSetup)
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

    private fun refreshUI() {
        val accessOn = SkyDroidAccessibilityService.isEnabled()
        val islandOn = SkyDroidAccessibilityService.instance?.isOverlayShowing() == true
        val isGame = Prefs.isGameMode(this)
        val onChat = tabGroup.checkedButtonId == R.id.btnTabChat

        val primary = ContextCompat.getColor(this, R.color.md_primary)
        val primaryCont = ContextCompat.getColor(this, R.color.md_primary_container)
        val muted = ContextCompat.getColor(this, R.color.md_on_surface_variant)
        val ok = ContextCompat.getColor(this, R.color.md_secondary)
        val warn = ContextCompat.getColor(this, R.color.md_warning)

        btnTabChat.backgroundTintList = ColorStateList.valueOf(if (onChat) primaryCont else 0)
        btnTabChat.setTextColor(if (onChat) primary else muted)
        btnTabChat.iconTint = ColorStateList.valueOf(if (onChat) primary else muted)

        btnTabSetup.backgroundTintList = ColorStateList.valueOf(if (!onChat) primaryCont else 0)
        btnTabSetup.setTextColor(if (!onChat) primary else muted)
        btnTabSetup.iconTint = ColorStateList.valueOf(if (!onChat) primary else muted)

        btnModeApp.backgroundTintList = ColorStateList.valueOf(if (!isGame) primaryCont else 0)
        btnModeApp.setTextColor(if (!isGame) primary else muted)
        btnModeGame.backgroundTintList = ColorStateList.valueOf(if (isGame) primaryCont else 0)
        btnModeGame.setTextColor(if (isGame) primary else muted)

        if (accessOn) {
            tvAccessStatus.text = "Connected"
            tvAccessStatus.setTextColor(ok)
            btnEnableAccess.text = "Manage"
        } else {
            tvAccessStatus.text = "Off · if blocked, tap App info → Allow restricted"
            tvAccessStatus.setTextColor(warn)
            btnEnableAccess.text = "Open"
        }

        tvSubtitle.text = when {
            accessOn && aiReady -> if (isGame) "Game mode · Ready" else "Ready · ∞"
            aiReady -> "AI online · turn on Accessibility"
            accessOn -> "Accessibility ready · connect AI"
            else -> "Setup needed"
        }
        btnToggleIsland.text = if (islandOn) "Hide" else "Island"
    }

    private fun saveFields() {
        val rawUrl = etVpsUrl.text?.toString().orEmpty()
        val model = etModel.text?.toString()?.trim().orEmpty().ifEmpty { Prefs.DEFAULT_MODEL }
        val speed = speeds.getOrElse(spSpeed.selectedItemPosition) { Prefs.DEFAULT_SPEED }
        val threads = etThreads.text?.toString()?.toIntOrNull() ?: Prefs.DEFAULT_THREADS
        val steps = if (swUnlimited.isChecked) 0 else (etMaxSteps.text?.toString()?.toIntOrNull() ?: 0)
        Prefs.save(this, rawUrl, model, speed, steps, threads, modeGroup.checkedButtonId == R.id.btnModeGame, false)
        etVpsUrl.setText(Prefs.getVpsUrl(this))
    }

    private fun runAutoConfigure(autoPull: Boolean) {
        val rawUrl = etVpsUrl.text?.toString().orEmpty().ifBlank { Prefs.getVpsUrl(this) }
        val preferred = etModel.text?.toString()?.trim().orEmpty().ifEmpty { Prefs.DEFAULT_MODEL }
        val threads = etThreads.text?.toString()?.toIntOrNull() ?: Prefs.DEFAULT_THREADS

        if (rawUrl.isBlank()) {
            tvVpsStatus.text = "Enter server address"
            return
        }

        pbAi.visibility = View.VISIBLE
        btnAutoConfig.isEnabled = false
        tvVpsStatus.text = "Connecting…"

        scope.launch {
            val res = withContext(Dispatchers.IO) {
                ollama.autoConfigure(rawUrl, preferred, threads, autoPull) { step ->
                    scope.launch { tvVpsStatus.text = step }
                }
            }
            pbAi.visibility = View.GONE
            btnAutoConfig.isEnabled = true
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
                ChatStore.add(ChatRole.SYSTEM, "AI connected: ${res.message}")
            } else {
                tvVpsStatus.setTextColor(ContextCompat.getColor(this@MainActivity, R.color.md_error))
                ChatStore.add(ChatRole.ERROR, "Connect failed: ${res.message}")
            }
            tvVpsStatus.text = res.message
            refreshUI()
        }
    }
}
