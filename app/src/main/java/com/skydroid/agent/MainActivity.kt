package com.skydroid.agent

import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.provider.Settings
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : AppCompatActivity() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val ollama = OllamaClient()

    private lateinit var tvAccessStatus: TextView
    private lateinit var tvVpsStatus: TextView
    private lateinit var etVpsUrl: EditText
    private lateinit var etModel: EditText
    private lateinit var etMaxSteps: EditText
    private lateinit var spSpeed: Spinner

    private val speeds = listOf("fast", "balanced", "deliberate")
    private val speedLabels = listOf("Fast (0-Think)", "Balanced", "Deliberate")

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        tvAccessStatus = findViewById(R.id.tvAccessStatus)
        tvVpsStatus = findViewById(R.id.tvVpsStatus)
        etVpsUrl = findViewById(R.id.etVpsUrl)
        etModel = findViewById(R.id.etModel)
        etMaxSteps = findViewById(R.id.etMaxSteps)
        spSpeed = findViewById(R.id.spSpeed)

        spSpeed.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, speedLabels)

        etVpsUrl.setText(Prefs.getVpsUrl(this))
        etModel.setText(Prefs.getModel(this))
        etMaxSteps.setText(Prefs.getMaxSteps(this).toString())
        val speedIdx = speeds.indexOf(Prefs.getSpeed(this)).coerceAtLeast(0)
        spSpeed.setSelection(speedIdx)

        findViewById<Button>(R.id.btnEnableAccess).setOnClickListener {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }

        findViewById<Button>(R.id.btnTestVps).setOnClickListener {
            saveSettings()
            testVps()
        }

        findViewById<Button>(R.id.btnLaunchOverlay).setOnClickListener {
            saveSettings()
            val svc = SkyDroidAccessibilityService.instance
            if (svc == null) {
                Toast.makeText(this, "Turn on SkyDroid Accessibility Service first", Toast.LENGTH_SHORT).show()
                startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            } else {
                svc.showOverlay()
                moveTaskToBack(true)
            }
        }

        findViewById<Button>(R.id.btnQuickRun).setOnClickListener {
            SkyDroidAccessibilityService.instance?.let {
                it.stopAgent("Hidden")
                it.hideOverlay()
            }
        }
    }

    override fun onResume() {
        super.onResume()
        refreshAccessBadge()
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private fun refreshAccessBadge() {
        if (SkyDroidAccessibilityService.isEnabled()) {
            tvAccessStatus.text = "Accessibility Service: READY"
            tvAccessStatus.setTextColor(Color.parseColor("#4ADE80"))
        } else {
            tvAccessStatus.text = "Accessibility Service: OFF"
            tvAccessStatus.setTextColor(Color.parseColor("#FBBF24"))
        }
    }

    private fun saveSettings() {
        val url = etVpsUrl.text.toString().trim().ifEmpty { Prefs.DEFAULT_VPS_URL }
        val model = etModel.text.toString().trim().ifEmpty { Prefs.DEFAULT_MODEL }
        val speed = speeds.getOrElse(spSpeed.selectedItemPosition) { "fast" }
        val steps = etMaxSteps.text.toString().toIntOrNull() ?: Prefs.DEFAULT_MAX_STEPS
        Prefs.save(this, url, model, speed, steps)
    }

    private fun testVps() {
        val url = Prefs.getVpsUrl(this)
        val model = Prefs.getModel(this)
        tvVpsStatus.text = "Testing $url …"
        tvVpsStatus.setTextColor(Color.parseColor("#93A6C6"))
        scope.launch {
            val res = withContext(Dispatchers.IO) { ollama.checkVps(url, model) }
            tvVpsStatus.text = res.message
            tvVpsStatus.setTextColor(
                Color.parseColor(
                    when {
                        res.ok && res.modelReady -> "#4ADE80"
                        res.ok -> "#FBBF24"
                        else -> "#F87171"
                    }
                )
            )
        }
    }
}
