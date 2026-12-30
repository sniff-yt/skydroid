package com.skydroid.agent

import android.content.Context

data class RouteDecision(
    val provider: ProviderType,
    val modelId: String,
    val reason: String
)

/**
 * Smart Auto-Router that picks the best available provider/model for each turn:
 * 1. Custom OpenAI-compatible key (if configured and user chose Custom/Auto/Keyless)
 * 2. Round-robin live Vision model for Vision/Game steps (particle-1 -> openrouter/free -> gemma4:31b)
 * 3. Sub-second text model for Fast UI steps (upstage/solar-mini-4-5-free -> beam -> kilo-auto/free)
 * 4. Downloaded Local Phone AI ONLY when vision is NOT required (never blind games!)
 * 5. Ollama VPS fallback
 */
object SmartRouter {
    private val visionCursor = java.util.concurrent.atomic.AtomicInteger(0)

    private val visionCandidates = listOf(
        CloudPreset("particle-ai/particle-1:free", "Particle 1 Free", ProviderCatalog.KILO_BASE, null, true, "0.8s · Vision"),
        CloudPreset("openrouter/free", "OpenRouter Free", ProviderCatalog.KILO_BASE, null, true, "Vision"),
        CloudPreset("gemma4:31b", "LLM7 · Gemma 4 31B", ProviderCatalog.LLM7_BASE, "unused", true, "Vision")
    )

    private val fastTextCandidates = listOf(
        CloudPreset("upstage/solar-mini-4-5-free", "Solar Mini 4.5 Free", ProviderCatalog.KILO_BASE, null, false, "0.7s · Fast"),
        CloudPreset("reflection/beam-contributor", "Beam Contributor", ProviderCatalog.KILO_BASE, null, false, "0.9s · Fast"),
        CloudPreset("kilo-auto/free", "Kilo Auto Free", ProviderCatalog.KILO_BASE, null, false, "Auto"),
        CloudPreset("openai-fast", "Pollinations Fast", ProviderCatalog.POLLINATIONS_BASE, null, false, "Anonymous")
    )

    fun choose(
        ctx: Context,
        requireVision: Boolean,
        hasCustomKey: Boolean,
        hasKiloKey: Boolean,
        hasDownloadedPhone: Boolean,
        hasVps: Boolean
    ): RouteDecision {
        val selected = Prefs.getProvider(ctx)

        // 1. Custom OpenAI-compatible API key takes priority when configured & Custom/Auto/Keyless.
        if (hasCustomKey && (selected == ProviderType.CUSTOM || selected == ProviderType.KEYLESS)) {
            return RouteDecision(
                provider = ProviderType.CUSTOM,
                modelId = Prefs.getCustomModel(ctx),
                reason = if (selected == ProviderType.CUSTOM) "Custom API selected" else "Custom API key configured"
            )
        }

        // Honor explicit user selection of VPS or Phone Local when ready.
        if (selected == ProviderType.OLLAMA && hasVps) {
            return RouteDecision(ProviderType.OLLAMA, Prefs.getModel(ctx), "Ollama VPS selected")
        }
        if (selected == ProviderType.PHONE_LOCAL && hasDownloadedPhone) {
            return RouteDecision(ProviderType.PHONE_LOCAL, Prefs.getPhoneModel(ctx), "Phone Local selected")
        }

        // 2 & 3. Pick live Vision (round-robin to spread free limits!) or Text cloud model.
        val pool = if (requireVision) visionCandidates else fastTextCandidates
        val healthy = pool.filter { preset ->
            val authForHost = hasKiloKey && preset.endpoint == ProviderCatalog.KILO_BASE
            !AiClient.isHostOnCooldown(preset.endpoint, hasApiKey = authForHost) &&
                !AiClient.isModelOnCooldown(preset.endpoint, preset.id, hasApiKey = authForHost)
        }
        val liveCloud = if (healthy.isNotEmpty()) {
            if (requireVision) healthy[Math.floorMod(visionCursor.getAndIncrement(), healthy.size)]
            else healthy.first()
        } else null
        if (liveCloud != null) {
            val routeProvider = when {
                hasKiloKey && liveCloud.endpoint == ProviderCatalog.KILO_BASE -> ProviderType.KILO
                selected == ProviderType.KILO && liveCloud.endpoint == ProviderCatalog.KILO_BASE -> ProviderType.KILO
                else -> ProviderType.KEYLESS
            }
            val label = if (requireVision) "Vision route" else "Fast UI route"
            return RouteDecision(
                provider = routeProvider,
                modelId = liveCloud.id,
                reason = "$label → ${liveCloud.label}"
            )
        }

        // 4. All free cloud hosts on cooldown: try Custom key or VPS; never silently fall back to blind Phone Local for Vision!
        if (hasCustomKey) {
            return RouteDecision(ProviderType.CUSTOM, Prefs.getCustomModel(ctx), "Cloud cooldown → Custom API")
        }
        if (hasVps) {
            return RouteDecision(ProviderType.OLLAMA, Prefs.getModel(ctx), "Cloud cooldown → Ollama VPS")
        }
        if (hasDownloadedPhone && !requireVision) {
            return RouteDecision(ProviderType.PHONE_LOCAL, Prefs.getPhoneModel(ctx), "Cloud cooldown → Phone Local")
        }

        // Default fallback so caller handles friendly cooldown message cleanly.
        val fallback = pool.first()
        return RouteDecision(
            provider = if (hasKiloKey && fallback.endpoint == ProviderCatalog.KILO_BASE) ProviderType.KILO else ProviderType.KEYLESS,
            modelId = fallback.id,
            reason = "Default cloud fallback"
        )
    }
}
