package com.llmhub.llmhub.inference

/** What the engines put around a model's reasoning in a streamed reply, as in LLM Hub. */
object ThinkingSentinels {
    const val THINK = "\u200B\u200BTHINK\u200B\u200B"
    const val END_THINK = "\u200B\u200BENDTHINK\u200B\u200B"
}
