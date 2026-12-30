package com.skydroid.agent

enum class ProviderType(val label: String) {
    KILO("Kilo API"),
    KEYLESS("Keyless Cloud"),
    PHONE_LOCAL("Phone Local AI"),
    OLLAMA("Ollama VPS"),
    CUSTOM("Custom API");

    companion object {
        fun fromName(name: String?): ProviderType =
            entries.firstOrNull { it.name.equals(name, ignoreCase = true) } ?: KEYLESS
    }
}

data class CloudPreset(
    val id: String,
    val label: String,
    val endpoint: String,
    val apiKeyPlaceholder: String?, // e.g. "unused" for LLM7, null for truly headerless
    val supportsVision: Boolean,
    val badge: String
)

data class PhoneModelPreset(
    val id: String,
    val label: String,
    val sizeLabel: String,
    val fileName: String,
    val downloadUrl: String
)

object ProviderCatalog {
    const val KILO_BASE = "https://api.kilo.ai/api/gateway/chat/completions"
    const val LLM7_BASE = "https://api.llm7.io/v1/chat/completions"
    const val POLLINATIONS_BASE = "https://text.pollinations.ai/openai"

    /** Free Kilo Gateway models (live-verified fastest first; automatic failover handles 429/503 rotation). */
    val KILO_MODELS: List<CloudPreset> = listOf(
        CloudPreset("upstage/solar-mini-4-5-free", "Solar Mini 4.5 Free", KILO_BASE, null, false, "0.8s · Fast UI ★"),
        CloudPreset("kilo-auto/free", "Kilo Auto Free", KILO_BASE, null, false, "0.7s · Auto ★"),
        CloudPreset("reflection/beam-contributor", "Beam Contributor", KILO_BASE, null, false, "0.8s · Fast UI"),
        CloudPreset("openrouter/free", "OpenRouter Free (Vision)", KILO_BASE, null, true, "0.7s · Vision ★"),
        CloudPreset("particle-ai/particle-1:free", "Particle 1 Free (Vision)", KILO_BASE, null, true, "Vision · Auto"),
        CloudPreset("recursive/flint-v1.1:free", "Flint v1.1 Free", KILO_BASE, null, false, "Reasoning · Free"),
        CloudPreset("liquid/lfm-3-1.7b:free", "LFM3 1.7B Free", KILO_BASE, null, false, "Reasoning · JSON"),
        CloudPreset("stealth/glyph-cluster", "Glyph Cluster", KILO_BASE, null, false, "Experimental")
    )

    /**
     * 10 keyless (non-local, non-VPS) cloud models ordered by live reliability & speed.
     * Automatic per-host cooldown skips rate-limited hosts immediately and fails over to LLM7/Pollinations!
     */
    val KEYLESS_CLOUD_MODELS: List<CloudPreset> = listOf(
        CloudPreset("upstage/solar-mini-4-5-free", "Kilo · Solar Mini 4.5", KILO_BASE, null, false, "0.8s · Fast UI ★"),
        CloudPreset("kilo-auto/free", "Kilo · Auto Free", KILO_BASE, null, false, "0.7s · Auto ★"),
        CloudPreset("openrouter/free", "Kilo · OpenRouter Free", KILO_BASE, null, true, "0.7s · Vision ★"),
        CloudPreset("reflection/beam-contributor", "Kilo · Beam Contributor", KILO_BASE, null, false, "0.8s · Fast UI"),
        CloudPreset("particle-ai/particle-1:free", "Kilo · Particle 1 VL", KILO_BASE, null, true, "Vision · Auto"),
        CloudPreset("gemma4:31b", "LLM7 · Gemma 4 31B", LLM7_BASE, "unused", true, "1.0s · Vision ★"),
        CloudPreset("openai-fast", "Pollinations · OpenAI Fast", POLLINATIONS_BASE, null, false, "Anonymous · 45s"),
        CloudPreset("recursive/flint-v1.1:free", "Kilo · Flint v1.1", KILO_BASE, null, false, "Reasoning · Free"),
        CloudPreset("liquid/lfm-3-1.7b:free", "Kilo · LFM3 1.7B", KILO_BASE, null, false, "Reasoning · JSON"),
        CloudPreset("stealth/glyph-cluster", "Kilo · Glyph Cluster", KILO_BASE, null, false, "Experimental")
    )

    /** Non-gated on-device MediaPipe .task models (run 100% locally on the phone — zero VPS, zero internet). */
    val PHONE_LOCAL_MODELS: List<PhoneModelPreset> = listOf(
        PhoneModelPreset(
            id = "smollm-135m",
            label = "SmolLM 135M (Fastest)",
            sizeLabel = "159 MB",
            fileName = "SmolLM-135M-Instruct_multi-prefill-seq_q8_ekv1280.task",
            downloadUrl = "https://huggingface.co/litert-community/SmolLM-135M-Instruct/resolve/main/SmolLM-135M-Instruct_multi-prefill-seq_q8_ekv1280.task"
        ),
        PhoneModelPreset(
            id = "qwen2.5-0.5b",
            label = "Qwen2.5 0.5B (Balanced)",
            sizeLabel = "521 MB",
            fileName = "Qwen2.5-0.5B-Instruct_multi-prefill-seq_q8_ekv1280.task",
            downloadUrl = "https://huggingface.co/litert-community/Qwen2.5-0.5B-Instruct/resolve/main/Qwen2.5-0.5B-Instruct_multi-prefill-seq_q8_ekv1280.task"
        ),
        PhoneModelPreset(
            id = "qwen2.5-1.5b",
            label = "Qwen2.5 1.5B (Smartest)",
            sizeLabel = "1.49 GB",
            fileName = "Qwen2.5-1.5B-Instruct_multi-prefill-seq_q8_ekv1280.task",
            downloadUrl = "https://huggingface.co/litert-community/Qwen2.5-1.5B-Instruct/resolve/main/Qwen2.5-1.5B-Instruct_multi-prefill-seq_q8_ekv1280.task"
        )
    )

    fun findKeyless(id: String): CloudPreset =
        KEYLESS_CLOUD_MODELS.firstOrNull { it.id.equals(id.trim(), ignoreCase = true) }
            ?: KEYLESS_CLOUD_MODELS.first()

    fun findKilo(id: String): CloudPreset =
        KILO_MODELS.firstOrNull { it.id.equals(id.trim(), ignoreCase = true) }
            ?: CloudPreset(
                id.trim().ifEmpty { KILO_MODELS.first().id },
                id,
                KILO_BASE,
                null,
                id.contains("vl", true) || id.contains("vision", true) || id.contains("particle", true) ||
                    id.contains("gemini", true) || id.contains("claude", true) || id.contains("gpt-4", true) ||
                    id.contains("gpt-5", true) || id.contains("gpt-6", true),
                "Custom"
            )

    fun findPhoneModel(id: String): PhoneModelPreset =
        PHONE_LOCAL_MODELS.firstOrNull { it.id == id } ?: PHONE_LOCAL_MODELS[1]

    /** Builds ordered automatic failover list starting with [primary]. In vision mode, never append blind text-only models! */
    fun failoverChain(primary: CloudPreset, requireVision: Boolean): List<CloudPreset> {
        val pool = if (requireVision) {
            KEYLESS_CLOUD_MODELS.filter { it.supportsVision }
        } else {
            // Put fastest text models right behind primary for sub-second recovery!
            KEYLESS_CLOUD_MODELS.filter { !it.supportsVision } + KEYLESS_CLOUD_MODELS.filter { it.supportsVision }
        }
        val base = if (requireVision && !primary.supportsVision) pool else (listOf(primary) + pool)
        return base.distinctBy { "${it.endpoint}|${it.id}" }
    }
}
