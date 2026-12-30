package com.skydroid.agent

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.util.TypedValue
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
    private val aiClient = AiClient(ollama)
    private val chatAdapter = ChatAdapter()

    private lateinit var rootLayout: LinearLayout
    private lateinit var statusDotHeader: View
    private lateinit var tvSubtitle: TextView
    private lateinit var btnToggleIsland: MaterialButton
    private lateinit var btnTabChat: TextView
    private lateinit var btnTabModels: TextView
    private lateinit var btnTabSetup: TextView
    private lateinit var panelChat: LinearLayout
    private lateinit var panelModels: View
    private lateinit var panelSetup: View

    // Chat views
    private lateinit var rvChat: RecyclerView
    private lateinit var chatEmptyBox: LinearLayout
    private lateinit var tvEmptyProvider: TextView
    private lateinit var chipTestAi: MaterialButton
    private lateinit var chipDemoSettings: MaterialButton
    private lateinit var bannerLimitRecovery: LinearLayout
    private lateinit var tvLimitBanner: TextView
    private lateinit var btnRecModels: TextView
    private lateinit var btnRecKey: TextView
    private lateinit var btnRecLocal: TextView
    private lateinit var btnRecSlow: TextView
    private lateinit var chipRunMode: TextView
    private lateinit var chipTerminal: TextView
    private lateinit var chipGuide: TextView
    private lateinit var chipPlayArena: TextView
    private lateinit var chipClear: TextView
    private lateinit var etChatInput: EditText
    private lateinit var btnChatSend: MaterialButton

    // Model Providers views
    private lateinit var cardKeyless: com.google.android.material.card.MaterialCardView
    private lateinit var cardKilo: com.google.android.material.card.MaterialCardView
    private lateinit var cardPhone: com.google.android.material.card.MaterialCardView
    private lateinit var cardOllama: com.google.android.material.card.MaterialCardView
    private lateinit var cardCustom: com.google.android.material.card.MaterialCardView
    private lateinit var tvActiveProviderPill: TextView
    private lateinit var badgeKeyless: TextView
    private lateinit var tvKeylessNote: TextView
    private lateinit var spKeylessCloud: Spinner
    private lateinit var btnUseKeyless: MaterialButton
    private lateinit var btnTestKeyless: MaterialButton

    private lateinit var badgeKilo: TextView
    private lateinit var spKiloModel: Spinner
    private lateinit var etKiloKey: EditText
    private lateinit var btnUseKilo: MaterialButton
    private lateinit var btnTestKilo: MaterialButton

    private lateinit var badgePhone: TextView
    private lateinit var tvPhoneStatus: TextView
    private lateinit var spPhoneModel: Spinner
    private lateinit var pbPhoneDownload: LinearProgressIndicator
    private lateinit var btnPhoneAction: MaterialButton
    private lateinit var btnPhoneDelete: MaterialButton

    private lateinit var badgeOllama: TextView
    private lateinit var tvVpsStatus: TextView
    private lateinit var pbAi: LinearProgressIndicator
    private lateinit var etVpsUrl: EditText
    private lateinit var spKeylessModel: Spinner
    private lateinit var etModel: EditText
    private lateinit var btnAutoConfig: MaterialButton
    private lateinit var btnPullModel: MaterialButton

    private lateinit var badgeCustom: TextView
    private lateinit var etCustomUrl: EditText
    private lateinit var etCustomModel: EditText
    private lateinit var etCustomKey: EditText
    private lateinit var btnUseCustom: MaterialButton
    private lateinit var btnTestCustom: MaterialButton

    // Setup views (AI Keyboard is now always AI-only & automatic — zero toggle!)
    private lateinit var tvAccessStatus: TextView
    private lateinit var btnEnableAccess: MaterialButton
    private lateinit var swShowCursor: MaterialSwitch
    private lateinit var swBuddyTouch: MaterialSwitch
    private lateinit var swSmartRouter: MaterialSwitch
    private lateinit var swReflexMode: MaterialSwitch
    private lateinit var swFineGrid: MaterialSwitch
    private lateinit var tvMacroStatus: TextView
    private lateinit var btnRecordDemo: MaterialButton
    private lateinit var btnMacros: MaterialButton
    private lateinit var tvGameHint: TextView
    private lateinit var spGameProfile: Spinner
    private lateinit var btnModeApp: TextView
    private lateinit var btnModeGame: TextView
    private lateinit var swUnlimited: MaterialSwitch
    private lateinit var etThreads: EditText
    private lateinit var etMaxSteps: EditText
    private lateinit var spSpeed: Spinner

    private val speeds = listOf("fast", "balanced", "deliberate")
    private val speedLabels = listOf("Fast", "Balanced", "Deliberate")
    private var activeTab = 0 // 0=Chat, 1=Models, 2=Setup
    private var sendAsAgent = false
    private var spinnerReadyOllama = false
    private var spinnerReadyKeyless = false
    private var spinnerReadyKilo = false
    private var spinnerReadyPhone = false
    private var spinnerReadyGame = false
    private var spinnerReadySpeed = false
    private var isDownloadingPhone = false

    private val chatListener: (List<ChatMessage>) -> Unit = { list ->
        chatAdapter.submit(list)
        chatEmptyBox.visibility = if (list.isEmpty()) View.VISIBLE else View.GONE
        if (list.isNotEmpty()) {
            rvChat.scrollToPosition(list.size - 1)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        setContentView(R.layout.activity_main)
        ChatStore.init(this)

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
            v.setPadding(sidePad, topBars.top, sidePad, maxOf(nav.bottom, ime.bottom))
            insets
        }

        bindViews()
        attachResponsiveTouch()
        setupChat()
        setupModelProviders()
        setupSettings()

        selectTab(0)
        ChatStore.subscribe(chatListener)
    }

    override fun onResume() {
        super.onResume()
        refreshUI()
    }

    override fun onDestroy() {
        ChatStore.unsubscribe(chatListener)
        scope.cancel()
        super.onDestroy()
    }

    private fun bindViews() {
        statusDotHeader = findViewById(R.id.statusDotHeader)
        tvSubtitle = findViewById(R.id.tvSubtitle)
        btnToggleIsland = findViewById(R.id.btnToggleIsland)
        btnTabChat = findViewById(R.id.btnTabChat)
        btnTabModels = findViewById(R.id.btnTabModels)
        btnTabSetup = findViewById(R.id.btnTabSetup)
        panelChat = findViewById(R.id.panelChat)
        panelModels = findViewById(R.id.panelModels)
        panelSetup = findViewById(R.id.panelSetup)

        rvChat = findViewById(R.id.rvChat)
        chatEmptyBox = findViewById(R.id.chatEmptyBox)
        tvEmptyProvider = findViewById(R.id.tvEmptyProvider)
        chipTestAi = findViewById(R.id.chipTestAi)
        chipDemoSettings = findViewById(R.id.chipDemoSettings)
        bannerLimitRecovery = findViewById(R.id.bannerLimitRecovery)
        tvLimitBanner = findViewById(R.id.tvLimitBanner)
        btnRecModels = findViewById(R.id.btnRecModels)
        btnRecKey = findViewById(R.id.btnRecKey)
        btnRecLocal = findViewById(R.id.btnRecLocal)
        btnRecSlow = findViewById(R.id.btnRecSlow)
        chipRunMode = findViewById(R.id.chipRunMode)
        chipTerminal = findViewById(R.id.chipTerminal)
        chipGuide = findViewById(R.id.chipGuide)
        chipPlayArena = findViewById(R.id.chipPlayArena)
        chipClear = findViewById(R.id.chipClear)
        etChatInput = findViewById(R.id.etChatInput)
        btnChatSend = findViewById(R.id.btnChatSend)

        cardKeyless = findViewById(R.id.cardKeyless)
        cardKilo = findViewById(R.id.cardKilo)
        cardPhone = findViewById(R.id.cardPhone)
        cardOllama = findViewById(R.id.cardOllama)
        cardCustom = findViewById(R.id.cardCustom)

        tvActiveProviderPill = findViewById(R.id.tvActiveProviderPill)
        badgeKeyless = findViewById(R.id.badgeKeyless)
        tvKeylessNote = findViewById(R.id.tvKeylessNote)
        spKeylessCloud = findViewById(R.id.spKeylessCloud)
        btnUseKeyless = findViewById(R.id.btnUseKeyless)
        btnTestKeyless = findViewById(R.id.btnTestKeyless)

        badgeKilo = findViewById(R.id.badgeKilo)
        spKiloModel = findViewById(R.id.spKiloModel)
        etKiloKey = findViewById(R.id.etKiloKey)
        btnUseKilo = findViewById(R.id.btnUseKilo)
        btnTestKilo = findViewById(R.id.btnTestKilo)

        badgePhone = findViewById(R.id.badgePhone)
        tvPhoneStatus = findViewById(R.id.tvPhoneStatus)
        spPhoneModel = findViewById(R.id.spPhoneModel)
        pbPhoneDownload = findViewById(R.id.pbPhoneDownload)
        btnPhoneAction = findViewById(R.id.btnPhoneAction)
        btnPhoneDelete = findViewById(R.id.btnPhoneDelete)

        badgeOllama = findViewById(R.id.badgeOllama)
        tvVpsStatus = findViewById(R.id.tvVpsStatus)
        pbAi = findViewById(R.id.pbAi)
        etVpsUrl = findViewById(R.id.etVpsUrl)
        spKeylessModel = findViewById(R.id.spKeylessModel)
        etModel = findViewById(R.id.etModel)
        btnAutoConfig = findViewById(R.id.btnAutoConfig)
        btnPullModel = findViewById(R.id.btnPullModel)

        badgeCustom = findViewById(R.id.badgeCustom)
        etCustomUrl = findViewById(R.id.etCustomUrl)
        etCustomModel = findViewById(R.id.etCustomModel)
        etCustomKey = findViewById(R.id.etCustomKey)
        btnUseCustom = findViewById(R.id.btnUseCustom)
        btnTestCustom = findViewById(R.id.btnTestCustom)

        tvAccessStatus = findViewById(R.id.tvAccessStatus)
        btnEnableAccess = findViewById(R.id.btnEnableAccess)
        swShowCursor = findViewById(R.id.swShowCursor)
        swBuddyTouch = findViewById(R.id.swBuddyTouch)
        swSmartRouter = findViewById(R.id.swSmartRouter)
        swReflexMode = findViewById(R.id.swReflexMode)
        swFineGrid = findViewById(R.id.swFineGrid)
        tvMacroStatus = findViewById(R.id.tvMacroStatus)
        btnRecordDemo = findViewById(R.id.btnRecordDemo)
        btnMacros = findViewById(R.id.btnMacros)
        tvGameHint = findViewById(R.id.tvGameHint)
        spGameProfile = findViewById(R.id.spGameProfile)
        btnModeApp = findViewById(R.id.btnModeApp)
        btnModeGame = findViewById(R.id.btnModeGame)
        swUnlimited = findViewById(R.id.swUnlimited)
        etThreads = findViewById(R.id.etThreads)
        etMaxSteps = findViewById(R.id.etMaxSteps)
        spSpeed = findViewById(R.id.spSpeed)
    }

    /** Crisp zero-lag spring press + haptic feedback on every interactive control. */
    private fun attachResponsiveTouch() {
        listOf(
            btnToggleIsland, btnTabChat, btnTabModels, btnTabSetup,
            chipTestAi, chipDemoSettings, btnRecModels, btnRecKey, btnRecLocal, btnRecSlow,
            chipRunMode, chipTerminal, chipGuide, chipPlayArena, chipClear, btnChatSend,
            btnUseKeyless, btnTestKeyless, btnUseKilo, btnTestKilo,
            btnPhoneAction, btnPhoneDelete, btnAutoConfig, btnPullModel, btnUseCustom, btnTestCustom,
            btnEnableAccess, btnRecordDemo, btnMacros, btnModeApp, btnModeGame
        ).forEach { TouchFeedback.attach(it, 0.94f) }
    }

    private fun setupChat() {
        rvChat.layoutManager = LinearLayoutManager(this).apply { stackFromEnd = true }
        rvChat.adapter = chatAdapter

        btnTabChat.setOnClickListener { selectTab(0) }
        btnTabModels.setOnClickListener { selectTab(1) }
        btnTabSetup.setOnClickListener { selectTab(2) }

        val pingAction = View.OnClickListener {
            selectTab(0)
            sendChatPrompt("Reply in 4 words: SkyDroid AI is working!")
        }
        chipTestAi.setOnClickListener(pingAction)

        btnRecModels.setOnClickListener { selectTab(1) }
        btnRecKey.setOnClickListener {
            selectTab(1)
            etKiloKey.post {
                etKiloKey.requestFocus()
                panelModels.scrollTo(0, cardKilo.top)
            }
        }
        btnRecLocal.setOnClickListener {
            val preset = ProviderCatalog.findPhoneModel(Prefs.getPhoneModel(this))
            if (LocalPhoneEngine.isDownloaded(this, preset)) {
                Prefs.setProvider(this, ProviderType.PHONE_LOCAL)
                ChatStore.add(ChatRole.SYSTEM, "Switched to Local Phone AI · ${preset.label} (text-only · sleep guard ON)")
                refreshUI()
            } else {
                selectTab(1)
                panelModels.post { panelModels.scrollTo(0, cardPhone.top) }
            }
        }
        btnRecSlow.setOnClickListener {
            Prefs.save(this, Prefs.getVpsUrl(this), speed = "deliberate")
            spSpeed.setSelection(speeds.indexOf("deliberate").coerceAtLeast(0))
            Toast.makeText(this, "Pacing set to Deliberate (saves free limits)", Toast.LENGTH_SHORT).show()
            refreshUI()
        }

        chipDemoSettings.setOnClickListener {
            val svc = SkyDroidAccessibilityService.instance
            if (svc == null) {
                ChatStore.add(ChatRole.ERROR, "Turn on Accessibility in Setup first to control apps.")
                selectTab(2)
                return@setOnClickListener
            }
            svc.startAgent("Open Settings", fromIsland = false, goHomeIfInSelf = true)
        }

        // Cute interactive Buddy preview right on the empty Chat screen!
        findViewById<SkyDroidBuddyView?>(R.id.emptyBuddyPreview)?.let { preview ->
            val cycle = listOf(BuddyMood.IDLE, BuddyMood.HAPPY, BuddyMood.GAME, BuddyMood.THINKING, BuddyMood.ACTING)
            var idx = 0
            TouchFeedback.attach(preview, 0.88f)
            preview.setOnClickListener {
                idx = (idx + 1) % cycle.size
                preview.mood = cycle[idx]
            }
        }

        chipRunMode.setOnClickListener {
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

        chipTerminal.setOnClickListener { openTerminalDialog() }
        chipGuide.setOnClickListener { openWebGuideDialog() }
        chipPlayArena.setOnClickListener { startActivity(Intent(this, PlayArenaActivity::class.java)) }
        chipClear.setOnClickListener { ChatStore.clear() }
        btnChatSend.setOnClickListener { submitChatBar() }
        etChatInput.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEND || actionId == EditorInfo.IME_ACTION_DONE) {
                submitChatBar()
                true
            } else false
        }

        btnToggleIsland.setOnClickListener {
            saveFields()
            val svc = SkyDroidAccessibilityService.instance
            if (svc == null) {
                Toast.makeText(this, "Turn on SkyDroid in Accessibility first", Toast.LENGTH_SHORT).show()
                selectTab(2)
                startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                return@setOnClickListener
            }
            if (svc.isOverlayShowing()) {
                svc.stopAgent("Buddy hidden")
                svc.hideOverlay()
                refreshUI()
            } else {
                svc.showOverlay(startExpanded = false)
                ChatStore.add(ChatRole.SYSTEM, "M3 Buddy active · tap Buddy anytime to command.")
                selectTab(0)
                moveTaskToBack(true)
            }
        }
    }

    private fun setupModelProviders() {
        // 1) Keyless Cloud (10 verified non-local, non-VPS models)
        val keylessLabels = ProviderCatalog.KEYLESS_CLOUD_MODELS.map { "${it.label}  ·  ${it.badge}" }
        spKeylessCloud.adapter = darkSpinnerAdapter(keylessLabels)
        val kIdx = ProviderCatalog.KEYLESS_CLOUD_MODELS.indexOfFirst { it.id == Prefs.getKeylessModel(this) }.coerceAtLeast(0)
        spKeylessCloud.setSelection(kIdx)
        spKeylessCloud.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, pos: Int, id: Long) {
                if (!spinnerReadyKeyless) { spinnerReadyKeyless = true; return }
                val m = ProviderCatalog.KEYLESS_CLOUD_MODELS[pos]
                Prefs.setKeylessModel(this@MainActivity, m.id)
                tvKeylessNote.text = "${m.id} · ${m.badge}"
                refreshUI()
            }
            override fun onNothingSelected(parent: AdapterView<*>?) = Unit
        }
        btnUseKeyless.setOnClickListener {
            AiClient.clearCooldowns()
            val m = ProviderCatalog.KEYLESS_CLOUD_MODELS[spKeylessCloud.selectedItemPosition]
            Prefs.setKeylessModel(this, m.id)
            Prefs.setProvider(this, ProviderType.KEYLESS)
            ChatStore.add(ChatRole.SYSTEM, "Switched to ${m.label} (${m.badge})")
            refreshUI()
        }
        btnTestKeyless.setOnClickListener {
            AiClient.clearCooldowns()
            val m = ProviderCatalog.KEYLESS_CLOUD_MODELS[spKeylessCloud.selectedItemPosition]
            Prefs.setKeylessModel(this, m.id)
            Prefs.setProvider(this, ProviderType.KEYLESS)
            refreshUI()
            selectTab(0)
            sendChatPrompt("Reply ONLY: OK")
        }

        // 2) Kilo API (free keyless out of the box, optional API key)
        val kiloLabels = ProviderCatalog.KILO_MODELS.map { "${it.label}  ·  ${it.badge}" }
        spKiloModel.adapter = darkSpinnerAdapter(kiloLabels)
        val klIdx = ProviderCatalog.KILO_MODELS.indexOfFirst { it.id == Prefs.getKiloModel(this) }.coerceAtLeast(0)
        spKiloModel.setSelection(klIdx)
        etKiloKey.setText(Prefs.getKiloKey(this))
        spKiloModel.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, pos: Int, id: Long) {
                if (!spinnerReadyKilo) { spinnerReadyKilo = true; return }
                Prefs.setKiloModel(this@MainActivity, ProviderCatalog.KILO_MODELS[pos].id)
                refreshUI()
            }
            override fun onNothingSelected(parent: AdapterView<*>?) = Unit
        }
        btnUseKilo.setOnClickListener {
            AiClient.clearCooldowns()
            val m = ProviderCatalog.KILO_MODELS[spKiloModel.selectedItemPosition]
            Prefs.setKiloKey(this, etKiloKey.text?.toString().orEmpty())
            Prefs.setKiloModel(this, m.id)
            Prefs.setProvider(this, ProviderType.KILO)
            ChatStore.add(ChatRole.SYSTEM, "Switched to Kilo API · ${m.label}")
            refreshUI()
        }
        btnTestKilo.setOnClickListener {
            AiClient.clearCooldowns()
            val m = ProviderCatalog.KILO_MODELS[spKiloModel.selectedItemPosition]
            Prefs.setKiloKey(this, etKiloKey.text?.toString().orEmpty())
            Prefs.setKiloModel(this, m.id)
            Prefs.setProvider(this, ProviderType.KILO)
            refreshUI()
            selectTab(0)
            sendChatPrompt("Reply ONLY: OK")
        }

        // 3) Local Phone AI (on-device MediaPipe .task — NOT VPS!)
        val phoneLabels = ProviderCatalog.PHONE_LOCAL_MODELS.map { "${it.label} · ${it.sizeLabel} · Text-only" }
        spPhoneModel.adapter = darkSpinnerAdapter(phoneLabels)
        val pIdx = ProviderCatalog.PHONE_LOCAL_MODELS.indexOfFirst { it.id == Prefs.getPhoneModel(this) }.coerceAtLeast(0)
        spPhoneModel.setSelection(pIdx)
        spPhoneModel.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, pos: Int, id: Long) {
                if (!spinnerReadyPhone) { spinnerReadyPhone = true; return }
                Prefs.setPhoneModel(this@MainActivity, ProviderCatalog.PHONE_LOCAL_MODELS[pos].id)
                refreshPhoneCard()
            }
            override fun onNothingSelected(parent: AdapterView<*>?) = Unit
        }
        btnPhoneAction.setOnClickListener {
            if (isDownloadingPhone) return@setOnClickListener
            val preset = ProviderCatalog.PHONE_LOCAL_MODELS[spPhoneModel.selectedItemPosition]
            Prefs.setPhoneModel(this, preset.id)
            if (LocalPhoneEngine.isDownloaded(this, preset)) {
                Prefs.setProvider(this, ProviderType.PHONE_LOCAL)
                ChatStore.add(ChatRole.SYSTEM, "Switched to Local Phone AI · ${preset.label} (text-only · sleep guard ON)")
                refreshUI()
            } else {
                downloadPhoneModel(preset)
            }
        }
        btnPhoneDelete.setOnClickListener {
            val preset = ProviderCatalog.PHONE_LOCAL_MODELS[spPhoneModel.selectedItemPosition]
            LocalPhoneEngine.deleteModel(this, preset)
            if (Prefs.getProvider(this) == ProviderType.PHONE_LOCAL) {
                Prefs.setProvider(this, ProviderType.KEYLESS)
            }
            Toast.makeText(this, "Deleted ${preset.label}", Toast.LENGTH_SHORT).show()
            refreshUI()
        }

        // 4) Ollama VPS (10 verified self-hosted models)
        val savedModel = Prefs.getModel(this)
        spKeylessModel.adapter = darkSpinnerAdapter(KeylessModels.ALL.map { it.displayName() })
        val oIdx = KeylessModels.ALL.indexOfFirst { it.id.equals(savedModel, ignoreCase = true) }
        if (oIdx >= 0) spKeylessModel.setSelection(oIdx)
        spKeylessModel.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, pos: Int, id: Long) {
                if (!spinnerReadyOllama) { spinnerReadyOllama = true; return }
                etModel.setText(KeylessModels.ALL[pos].id)
                saveFields()
            }
            override fun onNothingSelected(parent: AdapterView<*>?) = Unit
        }
        etVpsUrl.setText(Prefs.getVpsUrl(this))
        etModel.setText(savedModel)
        btnAutoConfig.setOnClickListener {
            saveFields()
            Prefs.setProvider(this, ProviderType.OLLAMA)
            runAutoConfigure(autoPull = true, exactPreferred = false)
        }
        btnPullModel.setOnClickListener {
            saveFields()
            Prefs.setProvider(this, ProviderType.OLLAMA)
            runAutoConfigure(autoPull = true, exactPreferred = true)
        }

        // 5) Custom OpenAI-compatible API (Gemini free tier / OpenRouter / Groq / any key)
        etCustomUrl.setText(Prefs.getCustomUrl(this))
        etCustomModel.setText(Prefs.getCustomModel(this))
        etCustomKey.setText(Prefs.getCustomKey(this))
        val saveCustom = {
            Prefs.setCustomUrl(this, etCustomUrl.text?.toString().orEmpty())
            Prefs.setCustomModel(this, etCustomModel.text?.toString().orEmpty())
            Prefs.setCustomKey(this, etCustomKey.text?.toString().orEmpty())
        }
        btnUseCustom.setOnClickListener {
            AiClient.clearCooldowns()
            saveCustom()
            Prefs.setProvider(this, ProviderType.CUSTOM)
            ChatStore.add(ChatRole.SYSTEM, "Switched to Custom API · ${Prefs.getCustomModel(this)}")
            refreshUI()
        }
        btnTestCustom.setOnClickListener {
            AiClient.clearCooldowns()
            saveCustom()
            Prefs.setProvider(this, ProviderType.CUSTOM)
            refreshUI()
            selectTab(0)
            sendChatPrompt("Reply ONLY: OK")
        }
    }

    private fun setupSettings() {
        spSpeed.adapter = darkSpinnerAdapter(speedLabels)
        etThreads.setText(Prefs.getThreads(this).toString())
        spSpeed.setSelection(speeds.indexOf(Prefs.getSpeed(this)).coerceAtLeast(0))

        val savedSteps = Prefs.getMaxSteps(this)
        swUnlimited.isChecked = savedSteps == 0
        etMaxSteps.visibility = if (savedSteps == 0) View.GONE else View.VISIBLE
        if (savedSteps > 0) etMaxSteps.setText(savedSteps.toString())

        btnModeApp.setOnClickListener {
            Prefs.setGameMode(this, false)
            SkyDroidAccessibilityService.instance?.syncModeFromPrefs()
            refreshUI()
        }
        btnModeGame.setOnClickListener {
            Prefs.setGameMode(this, true)
            SkyDroidAccessibilityService.instance?.syncModeFromPrefs()
            refreshUI()
        }
        swUnlimited.setOnCheckedChangeListener { _, checked ->
            etMaxSteps.visibility = if (checked) View.GONE else View.VISIBLE
            saveFields()
        }
        btnEnableAccess.setOnClickListener {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }

        // Smart Auto-Router, Reflex Mode, and Fine 48-box Grid
        swSmartRouter.isChecked = Prefs.isSmartRouterEnabled(this)
        swSmartRouter.setOnCheckedChangeListener { _, checked ->
            Prefs.setSmartRouterEnabled(this, checked)
        }
        swReflexMode.isChecked = Prefs.isReflexModeEnabled(this)
        swReflexMode.setOnCheckedChangeListener { _, checked ->
            Prefs.setReflexModeEnabled(this, checked)
        }
        swFineGrid.isChecked = Prefs.isFineGridEnabled(this)
        swFineGrid.setOnCheckedChangeListener { _, checked ->
            Prefs.setFineGridEnabled(this, checked)
        }

        // Demo & Macro Learner (e.g., record Roblox demo -> AI learns & replays at 0ms!)
        btnRecordDemo.setOnClickListener {
            val svc = SkyDroidAccessibilityService.instance
            if (svc == null) {
                Toast.makeText(this, "Turn on Accessibility first to record a demo", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            val nameEt = EditText(this).apply {
                hint = "Demo name (e.g. Roblox Play)"
                setText("Roblox Demo")
                setTextColor(ContextCompat.getColor(this@MainActivity, R.color.md_on_surface))
                setHintTextColor(ContextCompat.getColor(this@MainActivity, R.color.md_on_surface_variant))
                setPadding(dp(16), dp(12), dp(16), dp(12))
                background = ContextCompat.getDrawable(this@MainActivity, R.drawable.bg_input_round)
            }
            val wrap = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(20), dp(12), dp(20), dp(4))
                addView(nameEt)
            }
            val dlg = androidx.appcompat.app.AlertDialog.Builder(this)
                .setTitle("Record Game Demo")
                .setMessage("Tap the exact buttons you want Buddy to learn (e.g. Roblox Play → Jump). Tap Done on the pad when finished.")
                .setView(wrap)
                .setPositiveButton("Start") { _, _ ->
                    val name = nameEt.text?.toString()?.trim().orEmpty().ifEmpty { "Demo" }
                    svc.startDemoRecording(name)
                    moveTaskToBack(true)
                }
                .setNegativeButton("Cancel", null)
                .create()
            dlg.show()
            dlg.window?.setBackgroundDrawable(dialogBg())
        }

        btnMacros.setOnClickListener { openMacrosDialog() }

        // Visible M3 Expressive mouse cursor toggle (or AI-only)
        swShowCursor.isChecked = Prefs.showAiCursor(this)
        swShowCursor.setOnCheckedChangeListener { _, checked ->
            Prefs.setShowAiCursor(this, checked)
            SkyDroidAccessibilityService.instance?.syncCursorFromPrefs()
        }

        // Interactive Buddy Touch: Buddy glides right to each tap target!
        swBuddyTouch.isChecked = Prefs.buddyInteractiveTouch(this)
        swBuddyTouch.setOnCheckedChangeListener { _, checked ->
            Prefs.setBuddyInteractiveTouch(this, checked)
        }

        // Persist speed spinner immediately when changed
        spSpeed.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, pos: Int, id: Long) {
                if (!spinnerReadySpeed) { spinnerReadySpeed = true; return }
                saveFields()
            }
            override fun onNothingSelected(parent: AdapterView<*>?) = Unit
        }

        // 27-game built-in knowledge base selector
        val gameLabels = listOf("Auto-Detect (by app or goal)") +
            GameKnowledge.ALL.map { "${it.name} · ${it.genre}" }
        val gameIds = listOf(GameKnowledge.AUTO_ID) + GameKnowledge.ALL.map { it.id }
        spGameProfile.adapter = darkSpinnerAdapter(gameLabels)
        val gIdx = gameIds.indexOf(Prefs.getGameProfile(this)).coerceAtLeast(0)
        spGameProfile.setSelection(gIdx)
        spGameProfile.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, pos: Int, id: Long) {
                if (!spinnerReadyGame) { spinnerReadyGame = true; return }
                val pickedId = gameIds.getOrElse(pos) { GameKnowledge.AUTO_ID }
                Prefs.setGameProfile(this@MainActivity, pickedId)
                updateGameHintText()
            }
            override fun onNothingSelected(parent: AdapterView<*>?) = Unit
        }
        // Auto-save edits when leaving fields so nothing gets lost on tab switch
        val saveOnBlur = View.OnFocusChangeListener { _, hasFocus -> if (!hasFocus) saveFields() }
        etThreads.onFocusChangeListener = saveOnBlur
        etMaxSteps.onFocusChangeListener = saveOnBlur
        etKiloKey.onFocusChangeListener = View.OnFocusChangeListener { _, hasFocus ->
            if (!hasFocus) Prefs.setKiloKey(this, etKiloKey.text?.toString().orEmpty())
        }
        updateGameHintText()
    }

    private fun darkSpinnerAdapter(items: List<String>): ArrayAdapter<String> =
        ArrayAdapter(this, R.layout.item_spinner_selected, items).apply {
            setDropDownViewResource(R.layout.item_spinner_dropdown)
        }

    private fun openTerminalDialog() {
        val dm = resources.displayMetrics
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(14), dp(18), dp(10))
        }
        val outTv = TextView(this).apply {
            typeface = android.graphics.Typeface.MONOSPACE
            textSize = 11.5f
            setTextColor(ContextCompat.getColor(this@MainActivity, R.color.md_on_surface))
            setPadding(dp(14), dp(12), dp(14), dp(12))
            background = GradientDrawable().apply {
                setColor(ContextCompat.getColor(this@MainActivity, R.color.md_surface))
                cornerRadius = dp(18).toFloat()
                setStroke(1, ContextCompat.getColor(this@MainActivity, R.color.md_outline_variant))
            }
            text = "$ device\n" + DeviceTerminal.profileSummary(this@MainActivity, dm.widthPixels, dm.heightPixels, packageName) +
                "\n\nTap a chip below or type 'help'."
        }
        val cmdEt = EditText(this).apply {
            hint = "battery | screen | games | getprop ro.product.model"
            setHintTextColor(ContextCompat.getColor(this@MainActivity, R.color.md_on_surface_variant))
            setTextColor(ContextCompat.getColor(this@MainActivity, R.color.md_on_surface))
            typeface = android.graphics.Typeface.MONOSPACE
            textSize = 12.5f
            isSingleLine = true
            imeOptions = EditorInfo.IME_ACTION_GO
            setPadding(dp(14), dp(10), dp(14), dp(10))
            background = ContextCompat.getDrawable(this@MainActivity, R.drawable.bg_input_round)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(8) }
        }
        val scroll = android.widget.ScrollView(this).apply {
            addView(outTv)
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(210))
        }
        val runCmdText: (String) -> Unit = { rawCmd ->
            val c = rawCmd.trim()
            if (c.isNotEmpty()) {
                scope.launch {
                    val res = withContext(Dispatchers.IO) {
                        DeviceTerminal.exec(this@MainActivity, c, dm.widthPixels, dm.heightPixels)
                    }
                    val prev = outTv.text.toString().takeLast(900)
                    outTv.text = "$prev\n\n$ $c\n$res"
                    scroll.post { scroll.fullScroll(View.FOCUS_DOWN) }
                }
            }
        }
        val runCmd = {
            val c = cmdEt.text?.toString().orEmpty()
            cmdEt.setText("")
            runCmdText(c)
        }
        cmdEt.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_GO || actionId == EditorInfo.IME_ACTION_DONE) {
                runCmd(); true
            } else false
        }

        // 1-tap quick command chips so mobile users never have to type common probes!
        val chipScroll = android.widget.HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(10) }
        }
        val chipRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
        }
        for (probe in listOf("device", "battery", "memory", "screen", "games", "ime", "apps")) {
            val pill = TextView(this).apply {
                text = probe
                textSize = 11.5f
                setTextColor(ContextCompat.getColor(this@MainActivity, R.color.md_on_primary_container))
                setPadding(dp(12), dp(6), dp(12), dp(6))
                background = pillDrawable(ContextCompat.getColor(this@MainActivity, R.color.md_primary_container))
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { marginEnd = dp(6) }
                TouchFeedback.attach(this, 0.92f)
                setOnClickListener { runCmdText(probe) }
            }
            chipRow.addView(pill)
        }
        chipScroll.addView(chipRow)

        box.addView(scroll)
        box.addView(chipScroll)
        box.addView(cmdEt)
        val dialog = androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle("Device Terminal (Read-Only)")
            .setView(box)
            .setPositiveButton("Run", null)
            .setNeutralButton("Send to Chat") { _, _ ->
                ChatStore.add(ChatRole.SYSTEM, outTv.text.toString().takeLast(600), tag = "Terminal")
            }
            .setNegativeButton("Close", null)
            .create()
        dialog.show()
        dialog.window?.setBackgroundDrawable(
            GradientDrawable().apply {
                setColor(ContextCompat.getColor(this@MainActivity, R.color.md_surface_container))
                cornerRadius = dp(26).toFloat()
                setStroke(1, ContextCompat.getColor(this@MainActivity, R.color.md_outline_variant))
            }
        )
        dialog.getButton(androidx.appcompat.app.AlertDialog.BUTTON_POSITIVE)?.setOnClickListener {
            runCmd()
        }
    }

    private fun dialogBg(): GradientDrawable = GradientDrawable().apply {
        setColor(ContextCompat.getColor(this@MainActivity, R.color.md_surface_container))
        cornerRadius = dp(26).toFloat()
        setStroke(1, ContextCompat.getColor(this@MainActivity, R.color.md_outline_variant))
    }

    private fun openWebGuideDialog() {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(14), dp(18), dp(10))
        }
        val outTv = TextView(this).apply {
            textSize = 13f
            setTextColor(ContextCompat.getColor(this@MainActivity, R.color.md_on_surface))
            setPadding(dp(14), dp(12), dp(14), dp(12))
            background = GradientDrawable().apply {
                setColor(ContextCompat.getColor(this@MainActivity, R.color.md_surface))
                cornerRadius = dp(18).toFloat()
                setStroke(1, ContextCompat.getColor(this@MainActivity, R.color.md_outline_variant))
            }
            text = "Look up controls or walkthroughs for any game so Buddy learns how to play it!"
        }
        val qEt = EditText(this).apply {
            hint = "Roblox Doors | Poppy Playtime Ch 5 | Minecraft"
            setHintTextColor(ContextCompat.getColor(this@MainActivity, R.color.md_on_surface_variant))
            setTextColor(ContextCompat.getColor(this@MainActivity, R.color.md_on_surface))
            textSize = 13f
            isSingleLine = true
            imeOptions = EditorInfo.IME_ACTION_SEARCH
            setPadding(dp(14), dp(10), dp(14), dp(10))
            background = ContextCompat.getDrawable(this@MainActivity, R.drawable.bg_input_round)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(10) }
        }
        val search: (String) -> Unit = { q ->
            val clean = q.trim()
            if (clean.isNotEmpty()) {
                outTv.text = "Searching '$clean'…"
                scope.launch {
                    val res = withContext(Dispatchers.IO) { GameWebGuide.lookup(clean) }
                    outTv.text = "$clean\n\n$res"
                }
            }
        }
        qEt.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH || actionId == EditorInfo.IME_ACTION_DONE) {
                search(qEt.text?.toString().orEmpty()); true
            } else false
        }
        val chipRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(10) }
        }
        for (preset in listOf("Roblox", "Poppy Playtime 5", "Minecraft")) {
            val pill = TextView(this).apply {
                text = preset
                textSize = 11.5f
                setTextColor(ContextCompat.getColor(this@MainActivity, R.color.md_on_tertiary_container))
                setPadding(dp(12), dp(6), dp(12), dp(6))
                background = pillDrawable(ContextCompat.getColor(this@MainActivity, R.color.md_tertiary_container))
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { marginEnd = dp(6) }
                TouchFeedback.attach(this, 0.92f)
                setOnClickListener { qEt.setText(preset); search(preset) }
            }
            chipRow.addView(pill)
        }
        box.addView(outTv)
        box.addView(chipRow)
        box.addView(qEt)
        val dlg = androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle("AI Game Guide Browser")
            .setView(box)
            .setPositiveButton("Search", null)
            .setNeutralButton("Send to Chat") { _, _ ->
                ChatStore.add(ChatRole.AI, outTv.text.toString().take(500), tag = "Browse")
            }
            .setNegativeButton("Close", null)
            .create()
        dlg.show()
        dlg.window?.setBackgroundDrawable(dialogBg())
        dlg.getButton(androidx.appcompat.app.AlertDialog.BUTTON_POSITIVE)?.setOnClickListener {
            search(qEt.text?.toString().orEmpty())
        }
    }

    private fun openMacrosDialog() {
        val macros = MacroRecorder.listMacros(this)
        if (macros.isEmpty()) {
            val dlg = androidx.appcompat.app.AlertDialog.Builder(this)
                .setTitle("Saved Demos")
                .setMessage("No demos recorded yet. Tap Record to demonstrate Roblox Play or any tricky level.")
                .setPositiveButton("OK", null)
                .create()
            dlg.show()
            dlg.window?.setBackgroundDrawable(dialogBg())
            return
        }
        val labels = macros.map { "${it.name} (${it.steps.size} steps)" }.toTypedArray()
        val dlg = androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle("Saved Demos (Tap to Replay)")
            .setItems(labels) { _, which ->
                val chosen = macros[which]
                val svc = SkyDroidAccessibilityService.instance
                if (svc == null) {
                    Toast.makeText(this, "Turn on Accessibility first", Toast.LENGTH_SHORT).show()
                } else {
                    svc.playMacro(chosen.name)
                    moveTaskToBack(true)
                }
            }
            .setNegativeButton("Close", null)
            .create()
        dlg.show()
        dlg.window?.setBackgroundDrawable(dialogBg())
    }

    private fun updateGameHintText() {
        val p = GameKnowledge.findById(Prefs.getGameProfile(this))
        tvGameHint.text = p?.controlsHint?.take(96)?.plus("…")
            ?: "Auto-detects Poppy Playtime Ch. 5, Roblox, Minecraft & more"
    }

    private fun downloadPhoneModel(preset: PhoneModelPreset) {
        isDownloadingPhone = true
        pbPhoneDownload.visibility = View.VISIBLE
        pbPhoneDownload.progress = 0
        btnPhoneAction.isEnabled = false
        btnPhoneAction.text = "Downloading…"
        tvPhoneStatus.text = "Downloading ${preset.sizeLabel} to phone…"

        scope.launch {
            try {
                withContext(Dispatchers.IO) {
                    LocalPhoneEngine.download(this@MainActivity, preset) { pct, mbDone, mbTotal ->
                        scope.launch {
                            pbPhoneDownload.progress = pct
                            tvPhoneStatus.text = "Downloading ${mbDone} / ${mbTotal} MB ($pct%)"
                        }
                    }
                }
                Prefs.setProvider(this@MainActivity, ProviderType.PHONE_LOCAL)
                ChatStore.add(ChatRole.SYSTEM, "On-phone model ready: ${preset.label}")
            } catch (e: Exception) {
                tvPhoneStatus.text = e.message ?: "Download failed"
                ChatStore.add(ChatRole.ERROR, "Phone model download failed: ${e.message}")
            } finally {
                isDownloadingPhone = false
                pbPhoneDownload.visibility = View.GONE
                btnPhoneAction.isEnabled = true
                refreshUI()
            }
        }
    }

    private fun dp(v: Int): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), resources.displayMetrics).toInt()

    private fun selectTab(tab: Int) {
        activeTab = tab
        val panels = listOf(panelChat, panelModels, panelSetup)
        panels.forEachIndexed { idx, view ->
            if (idx == tab) {
                if (view.visibility != View.VISIBLE) {
                    view.alpha = 0f
                    view.visibility = View.VISIBLE
                    view.animate().alpha(1f).setDuration(120L).start()
                }
            } else {
                view.animate().cancel()
                view.visibility = View.GONE
            }
        }
        refreshUI()
    }

    private fun submitChatBar() {
        val text = etChatInput.text?.toString()?.trim().orEmpty()
        if (text.isEmpty()) return
        etChatInput.setText("")

        if (sendAsAgent) {
            val svc = SkyDroidAccessibilityService.instance
            if (svc == null) {
                ChatStore.add(ChatRole.ERROR, "Turn on Accessibility in Setup first.")
                selectTab(2)
                return
            }
            svc.startAgent(text, fromIsland = false, goHomeIfInSelf = true)
        } else {
            sendChatPrompt(text)
        }
    }

    private fun sendChatPrompt(text: String) {
        val label = aiClient.activeLabel(this)
        ChatStore.add(ChatRole.USER_APP, text, tag = "Chat")

        scope.launch {
            try {
                val (reply, ms) = withContext(Dispatchers.IO) {
                    aiClient.chat(this@MainActivity, text)
                }
                ChatStore.add(ChatRole.AI, reply, latencyMs = ms, tag = label)
                refreshUI()
            } catch (e: Exception) {
                ChatStore.add(ChatRole.ERROR, e.message ?: "Chat request failed")
                refreshUI()
            }
        }
    }

    private fun pillDrawable(color: Int): GradientDrawable = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(999).toFloat()
    }

    private fun refreshPhoneCard() {
        val preset = ProviderCatalog.PHONE_LOCAL_MODELS[spPhoneModel.selectedItemPosition]
        val downloaded = LocalPhoneEngine.isDownloaded(this, preset)
        if (!isDownloadingPhone) {
            btnPhoneAction.text = if (downloaded) "Use On-Phone" else "Download (${preset.sizeLabel})"
            btnPhoneDelete.visibility = if (downloaded) View.VISIBLE else View.GONE
            tvPhoneStatus.text = if (downloaded) {
                "Text-only · offline · no Vision/Games · sleep guard ON"
            } else {
                "Text-only · no Vision/Games · sleep guard ON"
            }
            tvPhoneStatus.setTextColor(
                ContextCompat.getColor(
                    this,
                    if (downloaded) R.color.md_on_surface_variant else R.color.md_warning
                )
            )
        }
    }

    private fun styleProviderCard(
        card: com.google.android.material.card.MaterialCardView,
        useBtn: MaterialButton,
        active: Boolean
    ) {
        val primary = ContextCompat.getColor(this, R.color.md_primary)
        val onPrimary = ContextCompat.getColor(this, R.color.md_on_primary)
        val inactiveBg = ContextCompat.getColor(this, R.color.md_surface_container_highest)
        val onSurface = ContextCompat.getColor(this, R.color.md_on_surface)
        card.strokeWidth = if (active) dp(1.5f.toInt().coerceAtLeast(2)) else 0
        card.strokeColor = if (active) primary else 0
        useBtn.backgroundTintList = android.content.res.ColorStateList.valueOf(if (active) primary else inactiveBg)
        useBtn.setTextColor(if (active) onPrimary else onSurface)
    }

    private fun refreshUI() {
        val accessOn = SkyDroidAccessibilityService.isEnabled()
        val islandOn = SkyDroidAccessibilityService.instance?.isOverlayShowing() == true
        val isGame = Prefs.isGameMode(this)
        val provider = Prefs.getProvider(this)
        val activeLabel = aiClient.activeLabel(this)
        val hasVision = aiClient.supportsVision(this)
        val capTag = if (hasVision) "Vision" else "Text-only"
        val cooldownSummary = AiClient.activeCooldownSummary()

        val primary = ContextCompat.getColor(this, R.color.md_primary)
        val onPrimary = ContextCompat.getColor(this, R.color.md_on_primary)
        val muted = ContextCompat.getColor(this, R.color.md_on_surface_variant)
        val ok = ContextCompat.getColor(this, R.color.md_secondary)
        val warn = ContextCompat.getColor(this, R.color.md_warning)

        btnTabChat.background = if (activeTab == 0) pillDrawable(primary) else null
        btnTabChat.setTextColor(if (activeTab == 0) onPrimary else muted)
        btnTabModels.background = if (activeTab == 1) pillDrawable(primary) else null
        btnTabModels.setTextColor(if (activeTab == 1) onPrimary else muted)
        btnTabSetup.background = if (activeTab == 2) pillDrawable(primary) else null
        btnTabSetup.setTextColor(if (activeTab == 2) onPrimary else muted)

        btnModeApp.background = if (!isGame) pillDrawable(primary) else null
        btnModeApp.setTextColor(if (!isGame) onPrimary else muted)
        btnModeGame.background = if (isGame) pillDrawable(primary) else null
        btnModeGame.setTextColor(if (isGame) onPrimary else muted)

        badgeKeyless.visibility = if (provider == ProviderType.KEYLESS) View.VISIBLE else View.GONE
        badgeKilo.visibility = if (provider == ProviderType.KILO) View.VISIBLE else View.GONE
        badgePhone.visibility = if (provider == ProviderType.PHONE_LOCAL) View.VISIBLE else View.GONE
        badgeOllama.visibility = if (provider == ProviderType.OLLAMA) View.VISIBLE else View.GONE
        badgeCustom.visibility = if (provider == ProviderType.CUSTOM) View.VISIBLE else View.GONE

        styleProviderCard(cardKeyless, btnUseKeyless, provider == ProviderType.KEYLESS)
        styleProviderCard(cardKilo, btnUseKilo, provider == ProviderType.KILO)
        styleProviderCard(cardPhone, btnPhoneAction, provider == ProviderType.PHONE_LOCAL)
        styleProviderCard(cardOllama, btnAutoConfig, provider == ProviderType.OLLAMA)
        styleProviderCard(cardCustom, btnUseCustom, provider == ProviderType.CUSTOM)

        tvActiveProviderPill.text = "Active: $activeLabel · $capTag" + (if (cooldownSummary != null) " · $cooldownSummary" else "")
        tvActiveProviderPill.setTextColor(if (cooldownSummary != null || (isGame && !hasVision)) warn else ok)
        tvEmptyProvider.text = if (provider == ProviderType.PHONE_LOCAL) {
            "$activeLabel · Text-only\nSafe for app UI (double-tap sleep guard ON)."
        } else {
            "$activeLabel · $capTag\nAI-only keyboard & boxes active automatically."
        }
        refreshPhoneCard()

        // Conditional recovery bar (shown ONLY on cloud limit or blind Game Mode warning — zero permanent clutter)
        when {
            cooldownSummary != null -> {
                bannerLimitRecovery.visibility = View.VISIBLE
                tvLimitBanner.text = cooldownSummary
            }
            isGame && !hasVision -> {
                bannerLimitRecovery.visibility = View.VISIBLE
                tvLimitBanner.text = "No Vision in Game Mode"
            }
            else -> bannerLimitRecovery.visibility = View.GONE
        }

        if (accessOn) {
            tvAccessStatus.text = "Connected"
            tvAccessStatus.setTextColor(ok)
            btnEnableAccess.text = "Manage"
        } else {
            tvAccessStatus.text = "Off · required for touch & screen"
            tvAccessStatus.setTextColor(warn)
            btnEnableAccess.text = "Open"
        }

        val wantCursor = Prefs.showAiCursor(this)
        if (swShowCursor.isChecked != wantCursor) swShowCursor.isChecked = wantCursor
        val wantBuddyTouch = Prefs.buddyInteractiveTouch(this)
        if (swBuddyTouch.isChecked != wantBuddyTouch) swBuddyTouch.isChecked = wantBuddyTouch
        val wantRouter = Prefs.isSmartRouterEnabled(this)
        if (swSmartRouter.isChecked != wantRouter) swSmartRouter.isChecked = wantRouter
        val wantReflex = Prefs.isReflexModeEnabled(this)
        if (swReflexMode.isChecked != wantReflex) swReflexMode.isChecked = wantReflex
        val wantFine = Prefs.isFineGridEnabled(this)
        if (swFineGrid.isChecked != wantFine) swFineGrid.isChecked = wantFine

        val macroCount = runCatching { MacroRecorder.listMacros(this).size }.getOrDefault(0)
        tvMacroStatus.text = if (macroCount == 0) {
            "Record a Roblox demo so Buddy learns & replays"
        } else {
            "$macroCount saved demo(s) · tap Saved to replay at 0ms"
        }
        updateGameHintText()

        val headerWarn = cooldownSummary != null || (isGame && !hasVision)
        statusDotHeader.background = pillDrawable(if (headerWarn) warn else if (accessOn) ok else primary)
        tvSubtitle.text = if (cooldownSummary != null) "$activeLabel · $cooldownSummary" else "$activeLabel · $capTag"
        btnToggleIsland.text = if (islandOn) "Hide" else "Buddy"
    }

    private fun saveFields() {
        val rawUrl = etVpsUrl.text?.toString().orEmpty()
        val model = etModel.text?.toString()?.trim().orEmpty().ifEmpty { Prefs.DEFAULT_MODEL }
        val speed = speeds.getOrElse(spSpeed.selectedItemPosition) { Prefs.DEFAULT_SPEED }
        val threads = etThreads.text?.toString()?.toIntOrNull() ?: Prefs.DEFAULT_THREADS
        val steps = if (swUnlimited.isChecked) 0 else (etMaxSteps.text?.toString()?.toIntOrNull() ?: 0)
        Prefs.save(this, rawUrl, model, speed, steps, threads, Prefs.isGameMode(this), false)
        if (rawUrl.isNotBlank()) etVpsUrl.setText(Prefs.getVpsUrl(this))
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
                Prefs.setProvider(this@MainActivity, ProviderType.OLLAMA)
                etVpsUrl.setText(res.vpsUrl)
                etModel.setText(res.model)
                tvVpsStatus.setTextColor(ContextCompat.getColor(this@MainActivity, R.color.md_secondary))
                ChatStore.add(ChatRole.SYSTEM, "VPS connected · ${res.message}")
            } else {
                tvVpsStatus.setTextColor(ContextCompat.getColor(this@MainActivity, R.color.md_error))
                ChatStore.add(ChatRole.ERROR, "VPS connect failed: ${res.message}")
            }
            tvVpsStatus.text = res.message
            refreshUI()
        }
    }
}
