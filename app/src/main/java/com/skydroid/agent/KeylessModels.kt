package com.skydroid.agent

data class KeylessModel(
    val id: String,
    val label: String,
    val size: String,
    val supportsVision: Boolean = true,
    val note: String
) {
    fun displayName(): String = "$id  ·  Vision ($size)"
}

/**
 * 10 verified, keyless, open-weight Vision-only models on Ollama
 * (all HTTP 200 on registry.ollama.ai & vision badge confirmed on ollama.com/library).
 * Runs privately on your self-hosted VPS with zero API keys.
 */
object KeylessModels {
    val ALL: List<KeylessModel> = listOf(
        KeylessModel("qwen3-vl:2b-instruct-q4_K_M", "Qwen3-VL 2B", "1.9 GB", true, "Default · best Vision + UI"),
        KeylessModel("qwen3.5:0.8b", "Qwen3.5 0.8B", "1.3 GB", true, "Ultra fast unified Vision"),
        KeylessModel("qwen3.5:2b", "Qwen3.5 2B", "2.7 GB", true, "Compact unified Vision"),
        KeylessModel("qwen3.5:4b", "Qwen3.5 4B", "3.3 GB", true, "Stronger unified Vision"),
        KeylessModel("qwen3-vl:4b-instruct-q4_K_M", "Qwen3-VL 4B", "3.3 GB", true, "High accuracy UI Vision"),
        KeylessModel("qwen2.5vl:3b", "Qwen2.5-VL 3B", "3.2 GB", true, "Reliable Qwen2.5 Vision"),
        KeylessModel("moondream:latest", "Moondream", "1.7 GB", true, "Compact Vision"),
        KeylessModel("granite3.2-vision:2b", "Granite 3.2 Vision 2B", "2.4 GB", true, "UI & document Vision"),
        KeylessModel("llava-phi3:latest", "LLaVA-Phi3", "2.9 GB", true, "Fast Phi-3 Vision"),
        KeylessModel("glm-ocr:latest", "GLM-OCR", "2.7 GB", true, "Screen text / OCR Vision")
    )

    fun byId(id: String): KeylessModel? =
        ALL.firstOrNull { it.id.equals(id.trim(), ignoreCase = true) }

    /** Returns true for all catalog presets and recognized vision Ollama tags. */
    fun supportsVision(modelId: String): Boolean {
        byId(modelId)?.let { return it.supportsVision }
        val l = modelId.lowercase()
        return l.contains("vl") || l.contains("vision") || l.contains("moondream") ||
            l.contains("ocr") || l.contains("minicpm") || l.contains("llava") ||
            l.contains("qwen3.5") || l.contains("gemma3:4b") || l.contains("gemma4")
    }
}
