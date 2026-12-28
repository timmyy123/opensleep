package com.llmhub.llmhub.data

import kotlin.math.abs

/** Inkling 2's template default thinking level ("high"). */
const val INKLING_DEFAULT_EFFORT = 0.7f

/** One thinking level: its effort value. */
data class ThinkingLevel(val effort: Float)

/**
 * Models whose chat template takes a thinking level, with the levels the template names. The picker replaces the
 * thinking switch. Its first entry, None, is the lowest choice: thinking off for models that can stop thinking; for
 * Inkling 2, which has no off, its lowest level ("none", effort 0), which still thinks, and that thought is shown.
 * Mistral 5 Nano has no off either, so its picker starts with Low instead of None. The other entries turn thinking on
 * at that level.
 *  - Inkling 2: "Thinking effort level: <0..0.99>" (InklingFormat.EFFORT_LEVELS).
 *  - Muse Glimmer: "Reasoning strength: low / medium / high / xhigh" (template default high).
 *  - Muse Glimmer 1.5: the same words, written as numbers (template default xhigh; MuseGlimmer15Format).
 *  - Mistral 5 Nano: "reasoning_effort": low / high / max (template default high; Mistral5Format).
 *  - GPT-OSS: "Reasoning: low / medium / high" (Harmony; template default medium).
 *  - Granite 4.2: low effort appends "{reasoning effort: low}" to the last user message; otherwise normal (high).
 * Effort values other than Inkling's are codes 1..4 (low, medium, high, xhigh).
 */
class ThinkingLevels(val levels: List<ThinkingLevel>, val default: Float) {
    /** The saved effort if it is one of this model's levels, else the model's default. */
    fun resolve(saved: Float?): Float =
        saved?.takeIf { s -> levels.drop(1).any { abs(it.effort - s) < 0.001f } } ?: default

    companion object {
        const val LOW = 1f
        const val MEDIUM = 2f
        const val HIGH = 3f
        const val XHIGH = 4f
        private val NONE = ThinkingLevel(0f)

        private val INKLING = ThinkingLevels(
            listOf(
                NONE,
                ThinkingLevel(0.1f),
                ThinkingLevel(0.2f),
                ThinkingLevel(0.7f),
                ThinkingLevel(0.9f),
                ThinkingLevel(0.99f),
            ),
            INKLING_DEFAULT_EFFORT,
        )
        private val MUSE = ThinkingLevels(
            listOf(
                NONE,
                ThinkingLevel(LOW),
                ThinkingLevel(MEDIUM),
                ThinkingLevel(HIGH),
                ThinkingLevel(XHIGH),
            ),
            HIGH,
        )
        private val MUSE_15 = ThinkingLevels(MUSE.levels, XHIGH)
        private val MISTRAL_5 = ThinkingLevels(
            listOf(
                ThinkingLevel(LOW),
                ThinkingLevel(HIGH),
                ThinkingLevel(XHIGH),
            ),
            HIGH,
        )
        private val GPT_OSS = ThinkingLevels(
            listOf(
                NONE,
                ThinkingLevel(LOW),
                ThinkingLevel(MEDIUM),
                ThinkingLevel(HIGH),
            ),
            MEDIUM,
        )
        private val GRANITE = ThinkingLevels(
            listOf(
                NONE,
                ThinkingLevel(LOW),
                ThinkingLevel(HIGH),
            ),
            HIGH,
        )

        fun forModel(model: LLMModel?): ThinkingLevels? {
            if (model == null) return null
            val name = model.name.lowercase()
            return when {
                model.isInkling2() -> INKLING
                model.isMistral5Nano() -> MISTRAL_5
                model.isMuseGlimmer15() -> MUSE_15
                name.contains("muse glimmer") || name.contains("muse-glimmer") -> MUSE
                name.contains("gpt-oss") || name.contains("gpt_oss") -> GPT_OSS
                name.contains("granite 4.2") || name.contains("granite-4.2") -> GRANITE
                else -> null
            }
        }

        /** The words the Muse Glimmer and GPT-OSS templates use for an effort code. */
        fun word(effort: Float): String = when {
            effort <= LOW -> "low"
            effort <= MEDIUM -> "medium"
            effort <= HIGH -> "high"
            else -> "xhigh"
        }
    }
}
