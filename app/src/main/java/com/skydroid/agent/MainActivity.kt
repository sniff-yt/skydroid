package com.skydroid.agent

import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.provider.Settings
import android.view.View
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.google.android.material.button.MaterialButton
import com.google.android.material.chip.Chip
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
    private lateinit var dotAccess: View
    private lateinit var dotAi: View
    private lateinit var tvAccessStatus: TextView
    private lateinit var tvVpsStatus: TextView
    private lateinit var pbAi: ProgressBar
    private lateinit var btnEnableAccess: MaterialButton
    private lateinit var btnAutoConfig: MaterialButton
    private lateinit var btnLaunchOverlay: MaterialButton
    private lateinit var etVpsUrl: TextInputEditText
    private lateinit var etModel: TextInputEditText
    private lateinit var etThreads: EditText
    private lateinit var etMaxSteps: EditText
    private lateinit var spSpeed: Spinner
    private lateinit var tvToggleAdvanced: TextView
    private lateinit var layoutAdvanced: LinearLayout

    private val speeds = listOf("fast", "balanced", "deliberate")
    private val speedLabels = listOf("Fast", "Balanced", "Deliberate")
    private var aiReady = false
    private var autoCheckedOnce = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        chipOverall = findViewById(R.id.chipOverall)
        dotAccess = findViewById(R.id.dotAccess)
        dotAi = findViewById(R.id.dotAi)
        tvAccessStatus = findViewById(R.id.tvAccessStatus)
        tvVpsStatus = findViewById(R.id.tvVpsStatus)
        pbAi = findViewById(R.id.pbAi)
        btnEnableAccess = findViewById(R.id.btnEnableAccess)
        btnAutoConfig = findViewById(R.id.btnAutoConfig)
        btnLaunchOverlay = findViewById(R.id.btnLaunchOverlay)
        etVpsUrl = findViewById(R.id.etVpsUrl)
        etModel = findViewById(R.id.etModel)
        etThreads = findViewById(R.id.etThreads)
        etMaxSteps = findViewById(R.id.etMaxSteps)
        spSpeed = findViewById(R.id.spSpeed)
        tvToggleAdvanced = findViewById(R.id.tvToggleAdvanced)
        layoutAdvanced = findViewById(R.id.layoutAdvanced)

        spSpeed.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, speedLabels)

        etVpsUrl.setText(Prefs.getVpsUrl(this))
        etModel.setText(Prefs.getModel(this))
        etThreads.setText(Prefs.getThreads(this).toString())
        etMaxSteps.setText(Prefs.getMaxSteps(this).toString())
        spSpeed.setSelection(speeds.indexOf(Prefs.getSpeed(this)).coerceAtLeast(0))

        btnEnableAccess.setOnClickListener {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }

        btnAutoConfig.setOnClickListener {
            saveFields()
            runAutoConfigure(autoPull = true)
        }

        tvToggleAdvanced.setOnClickListener {
            val open = layoutAdvanced.visibility != View.VISIBLE
            layoutAdvanced.visibility = if (open) View.VISIBLE else View.GONE
            tvToggleAdvanced.text = if (open) "Advanced ▴" else "Advanced ▾"
        }

        btnLaunchOverlay.setOnClickListener {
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
                refreshOverallState()
            } else {
                if (Prefs.getVpsUrl(this).isEmpty()) {
                    Toast.makeText(this, "Enter your VPS address & tap Auto Configure", Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                svc.showOverlay()
                moveTaskToBack(true)
            }
        }

        setDotColor(dotAi, R.color.md_on_surface_variant)
        refreshOverallState()
    }

    override fun onResume() {
        super.onResume()
        refreshOverallState()
        // Auto-verify saved VPS once on startup without user pressing anything
        if (!autoCheckedOnce && Prefs.getVpsUrl(this).isNotEmpty()) {
            autoCheckedOnce = true
            runAutoConfigure(autoPull = false)
        }
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private fun setDotColor(view: View, colorRes: Int) {
        view.background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(ContextCompat.getColor(this@MainActivity, colorRes))
        }
    }

    private fun refreshOverallState() {
        val accessOn = SkyDroidAccessibilityService.isEnabled()
        val overlayOn = SkyDroidAccessibilityService.instance?.isOverlayShowing() == true

        if (accessOn) {
            setDotColor(dotAccess, R.color.md_secondary)
            tvAccessStatus.text = "Ready"
            btnEnableAccess.text = "Manage"
        } else {
            setDotColor(dotAccess, R.color.md_warning)
            tvAccessStatus.text = "Permission needed"
            btnEnableAccess.text = "Enable"
        }

        val ready = accessOn && aiReady
        when {
            ready -> {
                chipOverall.text = "Ready"
                chipOverall.setTextColor(ContextCompat.getColor(this, R.color.md_secondary))
                chipOverall.chipBackgroundColor = ColorStateList.valueOf(ContextCompat.getColor(this, R.color.md_secondary_container))
            }
            accessOn || aiReady -> {
                chipOverall.text = "1 left"
                chipOverall.setTextColor(ContextCompat.getColor(this, R.color.md_warning))
                chipOverall.chipBackgroundColor = ColorStateList.valueOf(ContextCompat.getColor(this, R.color.md_warning_container))
            }
            else -> {
                chipOverall.text = "Setup"
                chipOverall.setTextColor(ContextCompat.getColor(this, R.color.md_warning))
                chipOverall.chipBackgroundColor = ColorStateList.valueOf(ContextCompat.getColor(this, R.color.md_warning_container))
            }
        }

        if (overlayOn) {
            btnLaunchOverlay.text = "Hide Floating Bar"
            btnLaunchOverlay.backgroundTintList = ColorStateList.valueOf(ContextCompat.getColor(this, R.color.md_surface_container_highest))
            btnLaunchOverlay.setTextColor(ContextCompat.getColor(this, R.color.md_on_surface))
        } else {
            btnLaunchOverlay.text = "Start SkyDroid"
            btnLaunchOverlay.backgroundTintList = ColorStateList.valueOf(ContextCompat.getColor(this, R.color.md_primary))
            btnLaunchOverlay.setTextColor(ContextCompat.getColor(this, R.color.md_on_primary))
        }
    }

    private fun saveFields() {
        val rawUrl = etVpsUrl.text?.toString().orEmpty()
        val model = etModel.text?.toString()?.trim().orEmpty().ifEmpty { Prefs.DEFAULT_MODEL }
        val speed = speeds.getOrElse(spSpeed.selectedItemPosition) { Prefs.DEFAULT_SPEED }
        val threads = etThreads.text?.toString()?.toIntOrNull() ?: Prefs.DEFAULT_THREADS
        val steps = etMaxSteps.text?.toString()?.toIntOrNull() ?: Prefs.DEFAULT_MAX_STEPS
        Prefs.save(this, rawUrl, model, speed, steps, threads)
        etVpsUrl.setText(Prefs.getVpsUrl(this))
    }

    private fun runAutoConfigure(autoPull: Boolean) {
        val rawUrl = etVpsUrl.text?.toString().orEmpty().ifBlank { Prefs.getVpsUrl(this) }
        val preferred = etModel.text?.toString()?.trim().orEmpty().ifEmpty { Prefs.DEFAULT_MODEL }
        val threads = etThreads.text?.toString()?.toIntOrNull() ?: Prefs.DEFAULT_THREADS

        if (rawUrl.isBlank()) {
            tvVpsStatus.text = "Enter your VPS IP or Tailscale address"
            setDotColor(dotAi, R.color.md_warning)
            return
        }

        pbAi.visibility = View.VISIBLE
        btnAutoConfig.isEnabled = false
        setDotColor(dotAi, R.color.md_primary)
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
                setDotColor(dotAi, R.color.md_secondary)
                tvVpsStatus.text = res.message
            } else {
                setDotColor(dotAi, R.color.md_error)
                tvVpsStatus.text = res.message
            }
            refreshOverallState()
        }
    }
}
