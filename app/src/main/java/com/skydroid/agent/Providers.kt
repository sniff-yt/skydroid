package com.skydroid.agent

enum class ProviderType(val label: String) {
    KILO("Kilo API"),
    KEYLESS("Keyless Cloud"),
    PHONE_LOCAL("Phone Vision AI"),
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
    val downloadUrl: String,
    val supportsVision: Boolean = true
)

object ProviderCatalog {
    const val KILO_BASE = "https://api.kilo.ai/api/gateway/chat/completions"
    const val LLM7_BASE = "https://api.llm7.io/v1/chat/completions"

    /** Free Kilo Gateway Vision-only models (live-listed with input_modalities containing "image"). */
    val KILO_MODELS: List<CloudPreset> = listOf(
        CloudPreset("particle-ai/particle-1:free", "Particle 1 Free (Vision)", KILO_BASE, null, true, "Fast · Vision ★"),
        CloudPreset("openrouter/free", "OpenRouter Free (Vision)", KILO_BASE, null, true, "Auto · Vision ★"),
        CloudPreset("nvidia/nemotron-3.5-super-vl:free", "Nemotron 3.5 Super VL", KILO_BASE, null, true, "Vision · Video"),
        CloudPreset("nvidia/nemotron-3-nano-omni-30b-a3b-reasoning:free", "Nemotron 3 Omni 30B", KILO_BASE, null, true, "Vision · Omni")
    )

    /**
     * Keyless cloud Vision-only models (non-local, non-VPS).
     * Pollinations text-only and all non-vision Kilo models were removed so every preset sees the screen.
     */
    val KEYLESS_CLOUD_MODELS: List<CloudPreset> = listOf(
        CloudPreset("particle-ai/particle-1:free", "Kilo · Particle 1 VL", KILO_BASE, null, true, "Fast · Vision ★"),
        CloudPreset("openrouter/free", "Kilo · OpenRouter Free VL", KILO_BASE, null, true, "Auto · Vision ★"),
        CloudPreset("gemma4:31b", "LLM7 · Gemma 4 31B VL", LLM7_BASE, "unused", true, "Vision · Turbo"),
        CloudPreset("nvidia/nemotron-3.5-super-vl:free", "Kilo · Nemotron 3.5 Super VL", KILO_BASE, null, true, "Vision · Video"),
        CloudPreset("nvidia/nemotron-3-nano-omni-30b-a3b-reasoning:free", "Kilo · Nemotron 3 Omni VL", KILO_BASE, null, true, "Vision · Omni")
    )

    /**
     * Non-gated on-device LiteRT-LM .litertlm Vision models (all verified gated=False & HTTP 200 on Hugging Face).
     * Run 100% locally on the phone via LiteRT-LM 0.19.1 — zero VPS, zero API key, zero internet after download.
     */
    val PHONE_LOCAL_MODELS: List<PhoneModelPreset> = listOf(
        PhoneModelPreset(
            id = "lfm2.5-vl-450m-int4",
            label = "LFM2.5-VL 450M INT4 (Fastest)",
            sizeLabel = "388 MB",
            fileName = "LFM2.5-VL-450M_int4.litertlm",
            downloadUrl = "https://huggingface.co/litert-community/LFM2.5-VL-450M/resolve/main/LFM2.5-VL-450M_int4.litertlm",
            supportsVision = true
        ),
        PhoneModelPreset(
            id = "lfm2.5-vl-450m-int8",
            label = "LFM2.5-VL 450M INT8 (Accurate)",
            sizeLabel = "538 MB",
            fileName = "LFM2.5-VL-450M_int8_fixB.litertlm",
            downloadUrl = "https://huggingface.co/litert-community/LFM2.5-VL-450M/resolve/main/LFM2.5-VL-450M_int8_fixB.litertlm",
            supportsVision = true
        ),
        PhoneModelPreset(
            id = "internvl3.5-1b",
            label = "InternVL3.5 1B (Balanced)",
            sizeLabel = "782 MB",
            fileName = "InternVL3_5-1B.litertlm",
            downloadUrl = "https://huggingface.co/litert-community/InternVL3_5-1B/resolve/main/model.litertlm",
            supportsVision = true
        ),
        PhoneModelPreset(
            id = "qwen2-vl-2b",
            label = "Qwen2-VL 2B (UI & OCR)",
            sizeLabel = "1.70 GB",
            fileName = "Qwen2-VL-2B.litertlm",
            downloadUrl = "https://huggingface.co/litert-community/Qwen2-VL-2B/resolve/main/Qwen2-VL-2B.litertlm",
            supportsVision = true
        ),
        PhoneModelPreset(
            id = "lfm3-vl-2b",
            label = "LFM3-VL 2B (Agentic)",
            sizeLabel = "1.98 GB",
            fileName = "LFM3-VL-2B_int4.litertlm",
            downloadUrl = "https://huggingface.co/litert-community/LFM3-VL-2B-LiteRT/resolve/main/LFM3-VL-2B_int4.litertlm",
            supportsVision = true
        ),
        PhoneModelPreset(
            id = "gemma-4-e2b",
            label = "Gemma 4 E2B (Smartest)",
            sizeLabel = "2.37 GB",
            fileName = "gemma-4-E2B-it.litertlm",
            downloadUrl = "https://huggingface.co/litert-community/gemma-4-E2B-it-litert-lm/resolve/main/gemma-4-E2B-it.litertlm",
            supportsVision = true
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
                supportsVision = true,
                "Custom VL"
            )

    fun findPhoneModel(id: String): PhoneModelPreset =
        PHONE_LOCAL_MODELS.firstOrNull { it.id == id } ?: PHONE_LOCAL_MODELS.first()

    /** Builds ordered Vision-only automatic failover list starting with [primary]. */
    fun failoverChain(primary: CloudPreset, @Suppress("UNUSED_PARAMETER") requireVision: Boolean = true): List<CloudPreset> {
        val pool = KEYLESS_CLOUD_MODELS.filter { it.supportsVision }
        val base = if (!primary.supportsVision) pool else (listOf(primary) + pool)
        return base.distinctBy { "${it.endpoint}|${it.id}" }
    }
}
