package io.github.romanvrable.localskydive.agent

import kotlin.math.roundToInt
import org.json.JSONException
import org.json.JSONObject

internal data class SicoReply(val summary: String, val action: AgentAction)

/**
 * The request and reply format of the official Sico-GUI harness
 * (microsoft/Sico, evolution/model-evolver/sico-gui). The model is trained against it.
 */
internal object SicoProtocol {
    /** The upstream system prompt rendered with scale_factor=1000, shipped unchanged. */
    const val SYSTEM_PROMPT_ASSET = "sico_gui_system_prompt.txt"

    private val summaryPattern = Regex("<summary>(.*?)</summary>", RegexOption.DOT_MATCHES_ALL)
    private val toolCallPattern = Regex("<tool_call>(.*?)</tool_call>", RegexOption.DOT_MATCHES_ALL)
    private val answerTags = Regex("</?(answer|tool_call)>")

    fun userPrompt(task: String, history: List<String>): String {
        val numbered = history.mapIndexed { index, summary -> "${index + 1}. $summary" }
        return "Task:\n$task\n\nHistory:\n${numbered.joinToString("\n")}".trim()
    }

    /** For showing a reply as it arrives: the step it chose, else the end of its reasoning. */
    fun preview(reply: String): String {
        val summary = reply.substringAfter("<summary>", "").substringBefore("</summary>").trim()
        if (summary.isNotEmpty()) return summary
        val reasoning = reply.substringBefore("</think>").replace("<think>", "")
            .replace(Regex("""\s+"""), " ").trim()
        // Cut at a word, so the tail does not start mid-word.
        return if (reasoning.length > 90) "…" + reasoning.takeLast(90).substringAfter(' ') else reasoning
    }

    /** Plain text for the reply to a screen question: the answer, or the step it proposes. */
    fun readableReply(reply: String): String {
        val text = reply.substringAfterLast("</think>").replace(answerTags, "").trim()
        val start = text.indexOf('{')
        val end = text.lastIndexOf('}')
        if (start < 0 || end < start) return text
        val action = try {
            var json = JSONObject(text.substring(start, end + 1))
            json.optJSONObject("arguments")?.let { json = it }
            // The model also writes answers under other names, such as "answer_text".
            val answer = json.optString("text")
            if (answer.isNotBlank() && json.optString("action_type") != "input_text") return answer
            action(json)
        } catch (error: JSONException) {
            return text
        } catch (error: IllegalArgumentException) {
            return text
        }
        return when (action) {
            is AgentAction.Click -> "Suggested step: ${action.describe()} ${near(action.point)}"
            is AgentAction.DoubleTap -> "Suggested step: ${action.describe()} ${near(action.point)}"
            is AgentAction.LongPress -> "Suggested step: ${action.describe()} ${near(action.point)}"
            is AgentAction.Drag ->
                "Suggested step: Drag from ${near(action.from)} to ${near(action.to)}"
            else -> "Suggested step: ${action.describe()}"
        }
    }

    private fun near(point: ScreenPoint): String {
        val row = listOf("top", "middle", "bottom")[(point.y * 3 / 1001)]
        val column = listOf("left", "centre", "right")[(point.x * 3 / 1001)]
        return if (row == "middle" && column == "centre") "near the centre" else "near the $row $column"
    }

    /** Reads the step summary and action, or throws [IllegalArgumentException]. */
    fun parseReply(reply: String): SicoReply {
        // Without the end of the reasoning, a tool call quoted inside it would look like the answer.
        require(reply.contains("</think>")) { "Sico's reasoning did not finish" }
        val text = reply.substringAfterLast("</think>").trimEnd()
        // A cut-off reply could also quote these markers from the screen; a finished one ends here.
        require(text.endsWith("</tool_call>")) { "Sico's reply did not finish" }
        val summary = summaryPattern.find(text)?.groupValues?.get(1)?.trim().orEmpty()
        val calls = toolCallPattern.findAll(text).toList()
        require(calls.size == 1) { "Sico did not return exactly one action" }
        return try {
            SicoReply(summary, action(JSONObject(calls.single().groupValues[1].trim())))
        } catch (error: JSONException) {
            throw IllegalArgumentException("Sico returned a malformed action", error)
        }
    }

    private fun action(json: JSONObject): AgentAction {
        // Tolerate the {"name": ..., "arguments": {...}} wrapper the prompt asks it not to use.
        json.optJSONObject("arguments")?.let { return action(it) }
        return when (val type = json.getString("action_type")) {
            "click" -> AgentAction.Click(point(json, "coordinate"))
            "double_tap" -> AgentAction.DoubleTap(point(json, "coordinate"))
            "long_press" -> AgentAction.LongPress(point(json, "coordinate"))
            "drag" -> AgentAction.Drag(point(json, "start_coordinate"), point(json, "end_coordinate"))
            "input_text" -> AgentAction.InputText(
                json.getString("text").also { require(it.length in 1..5_000) { "Invalid text" } },
            )
            "scroll" -> AgentAction.Scroll(
                ScrollDirection.entries.firstOrNull {
                    it.name.equals(json.getString("direction"), ignoreCase = true)
                } ?: throw IllegalArgumentException("Unknown scroll direction"),
            )
            "navigate_back" -> AgentAction.NavigateBack
            "navigate_home" -> AgentAction.NavigateHome
            "keyboard_enter" -> AgentAction.KeyboardEnter
            "wait" -> AgentAction.Wait
            "answer" -> AgentAction.Answer(json.getString("text"))
            "status" -> when (json.getString("goal_status")) {
                "complete" -> AgentAction.Status(complete = true)
                "infeasible" -> AgentAction.Status(complete = false)
                else -> throw IllegalArgumentException("Unknown goal status")
            }
            else -> throw IllegalArgumentException("Unknown action: ${type.take(40)}")
        }
    }

    private fun point(json: JSONObject, key: String): ScreenPoint {
        val values = json.getJSONArray(key)
        require(values.length() == 2) { "A coordinate needs x and y" }
        val x = values.getDouble(0)
        val y = values.getDouble(1)
        require(x in 0.0..1000.0 && y in 0.0..1000.0) { "Coordinate outside the screen" }
        return ScreenPoint(x.roundToInt(), y.roundToInt())
    }
}
