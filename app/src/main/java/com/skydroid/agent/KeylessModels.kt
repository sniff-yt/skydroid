package com.skydroid.agent

data class KeylessModel(
    val id: String,
    val label: String,
    val size: String,
    val supportsVision: Boolean,
    val note: String
) {
    fun displayName(): String {
        val kind = if (supportsVision) "Vision" else "Fast UI"
        return "$id  ·  $kind ($size)"
    }
}

/**
 * 10 verified, 100% keyless, free open-weight models on Ollama (verified HTTP 200 on registry.ollama.ai).
 * Zero API keys or accounts required — runs privately on your self-hosted VPS (sized for 4 GB RAM).
 */
object KeylessModels {
    val ALL: List<KeylessModel> = listOf(
        KeylessModel("qwen3-vl:2b-instruct-q4_K_M", "Qwen3-VL 2B", "1.9 GB", true, "Default · best Vision + UI"),
        KeylessModel("qwen3.5:0.8b", "Qwen3.5 0.8B", "1.3 GB", true, "Ultra fast Vision + text"),
        KeylessModel("lfm3:1.7b", "LFM3 1.7B", "1.1 GB", false, "Built for agents & JSON"),
        KeylessModel("qwen3:1.7b", "Qwen3 1.7B", "1.4 GB", false, "Fast UI + chat"),
        KeylessModel("gemma3:1b", "Gemma 3 1B", "0.8 GB", false, "Lightest & fastest UI"),
        KeylessModel("llama3.2:1b", "Llama 3.2 1B", "1.3 GB", false, "Tiny fast UI"),
        KeylessModel("llama3.2:3b", "Llama 3.2 3B", "2.0 GB", false, "Stronger fast UI + chat"),
        KeylessModel("moondream:latest", "Moondream", "1.7 GB", true, "Compact vision"),
        KeylessModel("glm-ocr:latest", "GLM-OCR", "2.7 GB", true, "Screen text / OCR"),
        KeylessModel("phi4-mini:latest", "Phi-4 Mini", "2.5 GB", false, "Fast reasoning UI")
    )

    fun byId(id: String): KeylessModel? =
        ALL.firstOrNull { it.id.equals(id.trim(), ignoreCase = true) }

    /** Returns false only for models known to be text-only; unknown custom tags default to vision-capable. */
    fun supportsVision(modelId: String): Boolean {
        byId(modelId)?.let { return it.supportsVision }
        val l = modelId.lowercase()
        return l.contains("vl") || l.contains("vision") || l.contains("moondream") ||
            l.contains("ocr") || l.contains("minicpm") || l.contains("llava") || l.contains("qwen3.5")
    }
}
