package com.llmhub.llmhub.data

/**
 * A model as LLM Hub's engines take it: LLM Hub's LLMModel cut down to what they read, plus the facts LLM Hub reads
 * from the model's file (its SharedModelsProvider sends them along).
 */
data class LLMModel(
    val name: String,
    /** The path the engine opens. For a model inside LLM Hub: see app.opensleep.domain.SharedModelFiles. */
    val path: String,
    val modelFormat: String, // "gguf" (llama.cpp), "litertlm" (LiteRT-LM), GeminiNano.FORMAT
    val sizeBytes: Long = 0L,
    val contextWindowSize: Int = 4096,
    val supportsVision: Boolean = false,
    val supportsThinking: Boolean = false,
    /** Whether LLM Hub offers the GPU for this model on this phone. */
    val supportsGpu: Boolean = false,
    /** Runs only on the GPU (Gemma-4 12B LiteRT-LM). */
    val gpuOnly: Boolean = false,
    /** Compiled for this phone's NPU: it runs only there. */
    val npu: Boolean = false,
    /** A mixture-of-experts GGUF: its experts are streamed from storage. */
    val isMoe: Boolean = false,
    /** Off: a mixture-of-experts GGUF is loaded into memory whole. */
    val flashStreaming: Boolean = true,
    /** A GGUF's layers, 0 when unknown. */
    val layers: Int = 0,
    /** A GGUF for which LLM Hub offers this phone's Hexagon NPU. */
    val hexagon: Boolean = false,
    /** The Hexagon NPU can read the prompt with this model's streamed experts. */
    val hexagonStreams: Boolean = false,
    /** The most layers that fit the Hexagon NPU with a context of 1024, 2048, ... tokens. */
    val hexagonLayers: List<Int> = emptyList(),
    /** "Custom" for a model the user imported into LLM Hub. */
    val source: String = "",
    /** An imported GGUF's own chat format, with {{SYSTEM}}, {{USER}} and {{ASSISTANT}} placeholders. */
    val promptTemplate: String? = null,
) {
    /** The most layers that fit the Hexagon NPU with a context of [contextTokens]. */
    fun hexagonLayerCap(contextTokens: Int): Int =
        if (hexagonLayers.isEmpty()) layers
        else hexagonLayers[((contextTokens + 1023) / 1024 - 1).coerceIn(hexagonLayers.indices)]
}

private val LFM3_SPEECH_NAME = Regex("""lfm3[ _-](audio|omni)""", RegexOption.IGNORE_CASE)

/** LFM3 Omni 2B. */
fun LLMModel.isLfm3Omni(): Boolean =
    modelFormat == "gguf" && LFM3_SPEECH_NAME.containsMatchIn(name) && name.contains("omni", ignoreCase = true)

/** Gemma 4 26B-A4B and 31B GGUF builds, whose chat template has a thinking switch. */
fun LLMModel.isGemma4GgufThinking(): Boolean =
    modelFormat == "gguf" &&
        (name.contains("Gemma-4 26B-A4B", ignoreCase = true) || name.contains("Gemma 4 26B-A4B", ignoreCase = true) ||
            name.contains("Gemma-4 31B", ignoreCase = true) || name.contains("Gemma 4 31B", ignoreCase = true))

/** Thinking Machines' Inkling 2 GGUF builds: their own block format and a thinking-effort switch (InklingFormat). */
fun LLMModel.isInkling2(): Boolean = modelFormat == "gguf" && name.contains("Inkling", ignoreCase = true)

/** Meta's Muse Glimmer 1.5 GGUF builds: a new system header, with the thinking level as a number (MuseGlimmer15Format). */
fun LLMModel.isMuseGlimmer15(): Boolean =
    name.contains("Muse Glimmer 1.5", ignoreCase = true) || name.contains("muse-glimmer-1.5", ignoreCase = true)

/** Mistral 5 Nano (NemoChonk) GGUF builds: a settings block with the thinking level and [THINK] blocks (Mistral5Format). */
fun LLMModel.isMistral5Nano(): Boolean =
    modelFormat == "gguf" &&
        (name.contains("Mistral 5 Nano", ignoreCase = true) || name.contains("mistral-5-nano", ignoreCase = true) ||
            name.contains("NemoChonk", ignoreCase = true))
