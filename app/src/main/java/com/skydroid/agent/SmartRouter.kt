package com.skydroid.agent

import android.content.Context

data class RouteDecision(
    val provider: ProviderType,
    val modelId: String,
    val reason: String
)

/**
 * Vision-only Smart Auto-Router that picks the best available Vision provider/model for each turn:
 * 1. Custom OpenAI-compatible key (if configured and user chose Custom/Auto/Keyless)
 * 2. Round-robin live cloud Vision model (Particle 1 -> OpenRouter Free -> Gemma 4 31B -> Nemotron VL)
 * 3. Downloaded on-device LiteRT-LM Vision model (offline fallback when cloud hosts are cooling down!)
 * 4. Ollama VPS Vision fallback
 */
object SmartRouter {
    private val visionCursor = java.util.concurrent.atomic.AtomicInteger(0)

    private val visionCandidates: List<CloudPreset>
        get() = ProviderCatalog.KEYLESS_CLOUD_MODELS.filter { it.supportsVision }

    fun choose(
        ctx: Context,
        @Suppress("UNUSED_PARAMETER") requireVision: Boolean = true,
        hasCustomKey: Boolean,
        hasKiloKey: Boolean,
        hasDownloadedPhone: Boolean,
        hasVps: Boolean
    ): RouteDecision {
        val selected = Prefs.getProvider(ctx)

        // 1. Custom OpenAI-compatible API key takes priority when configured & Custom/Keyless.
        if (hasCustomKey && (selected == ProviderType.CUSTOM || selected == ProviderType.KEYLESS)) {
            return RouteDecision(
                provider = ProviderType.CUSTOM,
                modelId = Prefs.getCustomModel(ctx),
                reason = if (selected == ProviderType.CUSTOM) "Custom API selected" else "Custom API key configured"
            )
        }

        // Honor explicit user selection of VPS or on-device Phone Vision when ready.
        if (selected == ProviderType.OLLAMA && hasVps) {
            return RouteDecision(ProviderType.OLLAMA, Prefs.getModel(ctx), "Ollama VPS Vision selected")
        }
        if (selected == ProviderType.PHONE_LOCAL && hasDownloadedPhone) {
            return RouteDecision(ProviderType.PHONE_LOCAL, Prefs.getPhoneModel(ctx), "Phone Vision selected")
        }

        // 2. Round-robin across healthy cloud Vision models to spread free limits.
        val pool = visionCandidates
        val healthy = pool.filter { preset ->
            val authForHost = hasKiloKey && preset.endpoint == ProviderCatalog.KILO_BASE
            !AiClient.isHostOnCooldown(preset.endpoint, hasApiKey = authForHost) &&
                !AiClient.isModelOnCooldown(preset.endpoint, preset.id, hasApiKey = authForHost)
        }
        val liveCloud = if (healthy.isNotEmpty()) {
            healthy[Math.floorMod(visionCursor.getAndIncrement(), healthy.size)]
        } else null
        if (liveCloud != null) {
            val routeProvider = when {
                hasKiloKey && liveCloud.endpoint == ProviderCatalog.KILO_BASE -> ProviderType.KILO
                selected == ProviderType.KILO && liveCloud.endpoint == ProviderCatalog.KILO_BASE -> ProviderType.KILO
                else -> ProviderType.KEYLESS
            }
            return RouteDecision(
                provider = routeProvider,
                modelId = liveCloud.id,
                reason = "Vision route → ${liveCloud.label}"
            )
        }

        // 3. All free cloud Vision hosts cooling down: Custom key -> On-device Phone Vision -> Ollama VPS.
        if (hasCustomKey) {
            return RouteDecision(ProviderType.CUSTOM, Prefs.getCustomModel(ctx), "Cloud cooldown → Custom Vision")
        }
        if (hasDownloadedPhone) {
            return RouteDecision(ProviderType.PHONE_LOCAL, Prefs.getPhoneModel(ctx), "Cloud cooldown → Phone Vision")
        }
        if (hasVps) {
            return RouteDecision(ProviderType.OLLAMA, Prefs.getModel(ctx), "Cloud cooldown → Ollama VPS Vision")
        }

        val fallback = pool.first()
        return RouteDecision(
            provider = if (hasKiloKey && fallback.endpoint == ProviderCatalog.KILO_BASE) ProviderType.KILO else ProviderType.KEYLESS,
            modelId = fallback.id,
            reason = "Default Vision fallback"
        )
    }
}
