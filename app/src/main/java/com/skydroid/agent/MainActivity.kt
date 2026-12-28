package com.skydroid.agent

import android.content.Intent
import android.content.res.ColorStateList
import android.os.Bundle
import android.provider.Settings
import android.view.View
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.google.android.material.button.MaterialButton
import com.google.android.material.button.MaterialButtonToggleGroup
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

    private lateinit var tvOverall: TextView
    private lateinit var tvAccessStatus: TextView
    private lateinit var tvVpsStatus: TextView
    private lateinit var tvTuningArrow: TextView
    private lateinit var pbAi: LinearProgressIndicator
    private lateinit var btnEnableAccess: MaterialButton
    private lateinit var btnAutoConfig: MaterialButton
    private lateinit var btnLaunchOverlay: MaterialButton
    private lateinit var modeGroup: MaterialButtonToggleGroup
    private lateinit var btnModeApp: MaterialButton
    private lateinit var btnModeGame: MaterialButton
    private lateinit var swUnlimited: MaterialSwitch
    private lateinit var etVpsUrl: TextInputEditText
    private lateinit var etModel: EditText
    private lateinit var etThreads: EditText
    private lateinit var etMaxSteps: EditText
    private lateinit var spSpeed: Spinner
    private lateinit var layoutAdvanced: LinearLayout

    private val speeds = listOf("fast", "balanced", "deliberate")
    private val speedLabels = listOf("Fast", "Balanced", "Deliberate")
    private var aiReady = false
    private var autoCheckedOnce = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        tvOverall = findViewById(R.id.tvOverall)
        tvAccessStatus = findViewById(R.id.tvAccessStatus)
        tvVpsStatus = findViewById(R.id.tvVpsStatus)
        tvTuningArrow = findViewById(R.id.tvTuningArrow)
        pbAi = findViewById(R.id.pbAi)
        btnEnableAccess = findViewById(R.id.btnEnableAccess)
        btnAutoConfig = findViewById(R.id.btnAutoConfig)
        btnLaunchOverlay = findViewById(R.id.btnLaunchOverlay)
        modeGroup = findViewById(R.id.modeGroup)
        btnModeApp = findViewById(R.id.btnModeApp)
        btnModeGame = findViewById(R.id.btnModeGame)
        swUnlimited = findViewById(R.id.swUnlimited)
        etVpsUrl = findViewById(R.id.etVpsUrl)
        etModel = findViewById(R.id.etModel)
        etThreads = findViewById(R.id.etThreads)
        etMaxSteps = findViewById(R.id.etMaxSteps)
        spSpeed = findViewById(R.id.spSpeed)
        layoutAdvanced = findViewById(R.id.layoutAdvanced)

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

        findViewById<View>(R.id.rowTuning).setOnClickListener {
            val open = layoutAdvanced.visibility != View.VISIBLE
            layoutAdvanced.visibility = if (open) View.VISIBLE else View.GONE
            tvTuningArrow.text = if (open) "Hide" else "Show"
        }

        btnEnableAccess.setOnClickListener {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }

        btnAutoConfig.setOnClickListener {
            saveFields()
            runAutoConfigure(autoPull = true)
        }

        btnLaunchOverlay.setOnClickListener {
            saveFields()
            val svc = SkyDroidAccessibilityService.instance
            if (svc == null) {
                Toast.makeText(this, "Enable SkyDroid in Accessibility settings", Toast.LENGTH_SHORT).show()
                startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                return@setOnClickListener
            }
            if (svc.isOverlayShowing()) {
                svc.stopAgent("Hidden")
                svc.hideOverlay()
                refreshUI()
            } else {
                if (Prefs.getVpsUrl(this).isEmpty()) {
                    Toast.makeText(this, "Enter server address first", Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                svc.showOverlay()
                moveTaskToBack(true)
            }
        }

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
        scope.cancel()
        super.onDestroy()
    }

    private fun refreshUI() {
        val accessOn = SkyDroidAccessibilityService.isEnabled()
        val overlayOn = SkyDroidAccessibilityService.instance?.isOverlayShowing() == true
        val isGame = Prefs.isGameMode(this)

        val primary = ContextCompat.getColor(this, R.color.md_primary)
        val primaryCont = ContextCompat.getColor(this, R.color.md_primary_container)
        val muted = ContextCompat.getColor(this, R.color.md_on_surface_variant)
        val ok = ContextCompat.getColor(this, R.color.md_secondary)
        val warn = ContextCompat.getColor(this, R.color.md_warning)

        btnModeApp.backgroundTintList = ColorStateList.valueOf(if (!isGame) primaryCont else 0)
        btnModeApp.setTextColor(if (!isGame) primary else muted)
        btnModeGame.backgroundTintList = ColorStateList.valueOf(if (isGame) primaryCont else 0)
        btnModeGame.setTextColor(if (isGame) primary else muted)

        if (accessOn) {
            tvAccessStatus.text = "On"
            tvAccessStatus.setTextColor(ok)
            btnEnableAccess.text = "Settings"
        } else {
            tvAccessStatus.text = "Off"
            tvAccessStatus.setTextColor(warn)
            btnEnableAccess.text = "Open"
        }

        when {
            accessOn && aiReady -> {
                tvOverall.text = "Ready"
                tvOverall.setTextColor(ok)
            }
            else -> {
                tvOverall.text = "Setup"
                tvOverall.setTextColor(muted)
            }
        }

        if (overlayOn) {
            btnLaunchOverlay.text = "Hide bar"
            btnLaunchOverlay.backgroundTintList = ColorStateList.valueOf(ContextCompat.getColor(this, R.color.md_surface_container_highest))
            btnLaunchOverlay.setTextColor(ContextCompat.getColor(this, R.color.md_on_surface))
        } else {
            btnLaunchOverlay.text = "Launch bar"
            btnLaunchOverlay.backgroundTintList = ColorStateList.valueOf(primary)
            btnLaunchOverlay.setTextColor(ContextCompat.getColor(this, R.color.md_on_primary))
        }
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
            tvVpsStatus.setTextColor(ContextCompat.getColor(this, R.color.md_on_surface_variant))
            return
        }

        pbAi.visibility = View.VISIBLE
        btnAutoConfig.isEnabled = false
        tvVpsStatus.text = "Connecting…"
        tvVpsStatus.setTextColor(ContextCompat.getColor(this, R.color.md_on_surface_variant))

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
            } else {
                tvVpsStatus.setTextColor(ContextCompat.getColor(this@MainActivity, R.color.md_error))
            }
            tvVpsStatus.text = res.message
            refreshUI()
        }
    }
}
