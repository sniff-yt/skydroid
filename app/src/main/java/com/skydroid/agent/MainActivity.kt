package com.skydroid.agent

import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.provider.Settings
import android.view.HapticFeedbackConstants
import android.view.View
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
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

    private lateinit var chipOverall: Chip
    private lateinit var modeGroup: MaterialButtonToggleGroup
    private lateinit var btnModeApp: MaterialButton
    private lateinit var btnModeGame: MaterialButton
    private lateinit var badgeAccess: FrameLayout
    private lateinit var iconAccess: ImageView
    private lateinit var badgeAi: FrameLayout
    private lateinit var iconAi: ImageView
    private lateinit var tvAccessStatus: TextView
    private lateinit var tvVpsStatus: TextView
    private lateinit var swHud: MaterialSwitch
    private lateinit var pbAi: LinearProgressIndicator
    private lateinit var btnEnableAccess: MaterialButton
    private lateinit var btnAutoConfig: MaterialButton
    private lateinit var btnToggleAdvanced: MaterialButton
    private lateinit var btnLaunchOverlay: MaterialButton
    private lateinit var etVpsUrl: TextInputEditText
    private lateinit var etModel: TextInputEditText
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

        chipOverall = findViewById(R.id.chipOverall)
        modeGroup = findViewById(R.id.modeGroup)
        btnModeApp = findViewById(R.id.btnModeApp)
        btnModeGame = findViewById(R.id.btnModeGame)
        badgeAccess = findViewById(R.id.badgeAccess)
        iconAccess = findViewById(R.id.iconAccess)
        badgeAi = findViewById(R.id.badgeAi)
        iconAi = findViewById(R.id.iconAi)
        tvAccessStatus = findViewById(R.id.tvAccessStatus)
        tvVpsStatus = findViewById(R.id.tvVpsStatus)
        swHud = findViewById(R.id.swHud)
        pbAi = findViewById(R.id.pbAi)
        btnEnableAccess = findViewById(R.id.btnEnableAccess)
        btnAutoConfig = findViewById(R.id.btnAutoConfig)
        btnToggleAdvanced = findViewById(R.id.btnToggleAdvanced)
        btnLaunchOverlay = findViewById(R.id.btnLaunchOverlay)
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
        val savedSteps = Prefs.getMaxSteps(this)
        etMaxSteps.setText(if (savedSteps == 0) "" else savedSteps.toString())
        spSpeed.setSelection(speeds.indexOf(Prefs.getSpeed(this)).coerceAtLeast(0))
        swHud.isChecked = Prefs.showVirtualHud(this)
        modeGroup.check(if (Prefs.isGameMode(this)) R.id.btnModeGame else R.id.btnModeApp)

        modeGroup.addOnButtonCheckedListener { _, checkedId, isChecked ->
            if (!isChecked) return@addOnButtonCheckedListener
            val isGame = checkedId == R.id.btnModeGame
            Prefs.setGameMode(this, isGame)
            SkyDroidAccessibilityService.instance?.syncModeFromPrefs()
            modeGroup.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            refreshUI()
        }

        swHud.setOnCheckedChangeListener { _, checked ->
            Prefs.save(this, Prefs.getVpsUrl(this), showHud = checked)
            SkyDroidAccessibilityService.instance?.syncModeFromPrefs()
        }

        btnEnableAccess.setOnClickListener { v ->
            pulse(v)
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }

        btnAutoConfig.setOnClickListener { v ->
            pulse(v)
            saveFields()
            runAutoConfigure(autoPull = true)
        }

        btnToggleAdvanced.setOnClickListener { v ->
            pulse(v)
            val open = layoutAdvanced.visibility != View.VISIBLE
            layoutAdvanced.visibility = if (open) View.VISIBLE else View.GONE
        }

        btnLaunchOverlay.setOnClickListener { v ->
            pulse(v)
            saveFields()
            val svc = SkyDroidAccessibilityService.instance
            if (svc == null) {
                Toast.makeText(this, "Enable SkyDroid Accessibility first", Toast.LENGTH_SHORT).show()
                startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                return@setOnClickListener
            }
            if (svc.isOverlayShowing()) {
                svc.stopAgent("Hidden")
                svc.hideOverlay()
                refreshUI()
            } else {
                if (Prefs.getVpsUrl(this).isEmpty()) {
                    Toast.makeText(this, "Enter VPS address & tap Auto Configure", Toast.LENGTH_SHORT).show()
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

    private fun pulse(v: View) {
        v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
        v.animate().scaleX(0.95f).scaleY(0.95f).setDuration(80).withEndAction {
            v.animate().scaleX(1f).scaleY(1f).setDuration(120).start()
        }.start()
    }

    private fun styleBadge(container: FrameLayout, icon: ImageView, bgRes: Int, tintRes: Int) {
        container.background = GradientDrawable().apply {
            cornerRadius = resources.displayMetrics.density * 14f
            setColor(ContextCompat.getColor(this@MainActivity, bgRes))
        }
        icon.imageTintList = ColorStateList.valueOf(ContextCompat.getColor(this, tintRes))
    }

    private fun refreshUI() {
        val accessOn = SkyDroidAccessibilityService.isEnabled()
        val overlayOn = SkyDroidAccessibilityService.instance?.isOverlayShowing() == true
        val isGame = Prefs.isGameMode(this)

        // Segmented toggle active tonal styling
        val primary = ContextCompat.getColor(this, R.color.md_primary)
        val primaryCont = ContextCompat.getColor(this, R.color.md_primary_container)
        val violet = ContextCompat.getColor(this, R.color.md_tertiary)
        val violetCont = ContextCompat.getColor(this, R.color.md_tertiary_container)
        val muted = ContextCompat.getColor(this, R.color.md_on_surface_variant)
        val transparent = 0

        btnModeApp.backgroundTintList = ColorStateList.valueOf(if (!isGame) primaryCont else transparent)
        btnModeApp.setTextColor(if (!isGame) primary else muted)
        btnModeApp.iconTint = ColorStateList.valueOf(if (!isGame) primary else muted)

        btnModeGame.backgroundTintList = ColorStateList.valueOf(if (isGame) violetCont else transparent)
        btnModeGame.setTextColor(if (isGame) violet else muted)
        btnModeGame.iconTint = ColorStateList.valueOf(if (isGame) violet else muted)

        if (accessOn) {
            styleBadge(badgeAccess, iconAccess, R.color.md_secondary_container, R.color.md_secondary)
            tvAccessStatus.text = "Ready · Mouse, Keyboard & Screen"
            btnEnableAccess.text = "Manage"
        } else {
            styleBadge(badgeAccess, iconAccess, R.color.md_warning_container, R.color.md_warning)
            tvAccessStatus.text = "Enable Accessibility"
            btnEnableAccess.text = "Enable"
        }

        if (aiReady) {
            styleBadge(badgeAi, iconAi, if (isGame) R.color.md_tertiary_container else R.color.md_secondary_container, if (isGame) R.color.md_tertiary else R.color.md_secondary)
        } else {
            styleBadge(badgeAi, iconAi, R.color.md_primary_container, R.color.md_primary)
        }

        val ready = accessOn && aiReady
        chipOverall.text = when {
            ready && isGame -> "Game Ready"
            ready -> "Ready"
            accessOn || aiReady -> "1 left"
            else -> "Setup"
        }
        val chipTextColor = if (ready && isGame) R.color.md_tertiary else if (ready) R.color.md_secondary else R.color.md_warning
        val chipBgColor = if (ready && isGame) R.color.md_tertiary_container else if (ready) R.color.md_secondary_container else R.color.md_warning_container
        chipOverall.setTextColor(ContextCompat.getColor(this, chipTextColor))
        chipOverall.chipBackgroundColor = ColorStateList.valueOf(ContextCompat.getColor(this, chipBgColor))

        if (overlayOn) {
            btnLaunchOverlay.text = "Hide Floating Dock"
            btnLaunchOverlay.backgroundTintList = ColorStateList.valueOf(ContextCompat.getColor(this, R.color.md_surface_container_highest))
            btnLaunchOverlay.setTextColor(ContextCompat.getColor(this, R.color.md_on_surface))
            btnLaunchOverlay.iconTint = ColorStateList.valueOf(ContextCompat.getColor(this, R.color.md_on_surface))
        } else {
            btnLaunchOverlay.text = if (isGame) "Start Game AI  ∞" else "Start SkyDroid  ∞"
            val bg = if (isGame) R.color.md_tertiary else R.color.md_primary
            val fg = if (isGame) R.color.md_on_tertiary else R.color.md_on_primary
            btnLaunchOverlay.backgroundTintList = ColorStateList.valueOf(ContextCompat.getColor(this, bg))
            btnLaunchOverlay.setTextColor(ContextCompat.getColor(this, fg))
            btnLaunchOverlay.iconTint = ColorStateList.valueOf(ContextCompat.getColor(this, fg))
        }
    }

    private fun saveFields() {
        val rawUrl = etVpsUrl.text?.toString().orEmpty()
        val model = etModel.text?.toString()?.trim().orEmpty().ifEmpty { Prefs.DEFAULT_MODEL }
        val speed = speeds.getOrElse(spSpeed.selectedItemPosition) { Prefs.DEFAULT_SPEED }
        val threads = etThreads.text?.toString()?.toIntOrNull() ?: Prefs.DEFAULT_THREADS
        val steps = etMaxSteps.text?.toString()?.trim().orEmpty().toIntOrNull() ?: 0 // blank = ∞ Unlimited
        Prefs.save(this, rawUrl, model, speed, steps, threads, modeGroup.checkedButtonId == R.id.btnModeGame, swHud.isChecked)
        etVpsUrl.setText(Prefs.getVpsUrl(this))
    }

    private fun runAutoConfigure(autoPull: Boolean) {
        val rawUrl = etVpsUrl.text?.toString().orEmpty().ifBlank { Prefs.getVpsUrl(this) }
        val preferred = etModel.text?.toString()?.trim().orEmpty().ifEmpty { Prefs.DEFAULT_MODEL }
        val threads = etThreads.text?.toString()?.toIntOrNull() ?: Prefs.DEFAULT_THREADS

        if (rawUrl.isBlank()) {
            tvVpsStatus.text = "Enter your VPS IP or Tailscale address"
            return
        }

        pbAi.visibility = View.VISIBLE
        btnAutoConfig.isEnabled = false
        tvVpsStatus.text = "Auto-configuring…"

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
                    threads
                )
                etVpsUrl.setText(res.vpsUrl)
                etModel.setText(res.model)
            }
            tvVpsStatus.text = res.message
            refreshUI()
        }
    }
}
