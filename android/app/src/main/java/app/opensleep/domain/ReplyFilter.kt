package app.opensleep.domain

import com.llmhub.llmhub.inference.ThinkingSentinels

/**
 * Keeps a model's reasoning out of the sleep coach's reply. The engines stream it between [ThinkingSentinels]; the chat
 * shows its "thinking" line until the answer starts.
 */
class ReplyFilter {
    private val raw = StringBuilder()

    /** Adds a streamed piece and returns the answer so far (empty while the model is still thinking). */
    fun add(piece: String): String {
        raw.append(piece)
        return answer()
    }

    /** The finished reply. A model that never left its reasoning (cut off, or no answer marked) shows what it wrote. */
    fun finish(): String = answer().ifBlank {
        listOf(ThinkingSentinels.THINK, ThinkingSentinels.END_THINK, "<think>", "</think>")
            .fold(raw.toString()) { text, mark -> text.replace(mark, "") }.trim()
    }

    private fun answer(): String {
        // Asked not to reason, some models do it anyway and mark only the end.
        val text = raw.toString()
            .replace("<think>", ThinkingSentinels.THINK)
            .replace("</think>", ThinkingSentinels.END_THINK)
            .let { text ->
                val end = text.indexOf(ThinkingSentinels.END_THINK)
                val open = text.indexOf(ThinkingSentinels.THINK)
                if (end >= 0 && (open < 0 || open > end)) text.substring(end + ThinkingSentinels.END_THINK.length) else text
            }
        val answer = StringBuilder()
        var at = 0
        while (true) {
            val open = text.indexOf(ThinkingSentinels.THINK, at)
            if (open < 0) {
                answer.append(text, at, text.length)
                break
            }
            answer.append(text, at, open)
            val close = text.indexOf(ThinkingSentinels.END_THINK, open)
            if (close < 0) break
            at = close + ThinkingSentinels.END_THINK.length
        }
        return answer.toString().trimStart()
    }
}
