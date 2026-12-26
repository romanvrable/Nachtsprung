package io.github.romanvrable.localskydive.agent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class SicoProtocolTest {
    @Test
    fun userPromptMatchesTheHarnessFormat() {
        assertEquals("Task:\nTurn on Wi-Fi\n\nHistory:", SicoProtocol.userPrompt("Turn on Wi-Fi", emptyList()))
        assertEquals("Task:\nT\n\nHistory:\n1. one\n2. two", SicoProtocol.userPrompt("T", listOf("one", "two")))
    }

    @Test
    fun readsTheActionAfterTheReasoning() {
        val reply = SicoProtocol.parseReply(
            "<think>Maybe <tool_call>{\"action_type\":\"navigate_home\"}</tool_call></think>\n" +
                "<summary>Open Settings.</summary>\n" +
                "<tool_call>{\"action_type\":\"click\",\"coordinate\":[500.6,411]}</tool_call>",
        )
        assertEquals("Open Settings.", reply.summary)
        assertEquals(AgentAction.Click(ScreenPoint(501, 411)), reply.action)
    }

    @Test
    fun readsEveryKindOfArgument() {
        fun action(json: String) = SicoProtocol.parseReply("</think><tool_call>$json</tool_call>").action
        assertEquals(
            AgentAction.Drag(ScreenPoint(1, 2), ScreenPoint(3, 4)),
            action("""{"action_type":"drag","start_coordinate":[1,2],"end_coordinate":[3,4]}"""),
        )
        assertEquals(AgentAction.InputText("Grüße"), action("""{"action_type":"input_text","text":"Grüße"}"""))
        assertEquals(
            AgentAction.Scroll(ScrollDirection.DOWN),
            action("""{"action_type":"scroll","direction":"down"}"""),
        )
        assertEquals(
            AgentAction.Status(complete = false),
            action("""{"action_type":"status","goal_status":"infeasible"}"""),
        )
        assertEquals(
            AgentAction.NavigateBack,
            action("""{"name":"x","arguments":{"action_type":"navigate_back"}}"""),
        )
    }

    @Test
    fun rejectsRepliesThatCannotBeActedOnSafely() {
        for (reply in listOf(
            "I will tap the button.",
            "<tool_call>{\"action_type\":\"click\"}</tool_call>",
            "<tool_call>{\"action_type\":\"click\",\"coordinate\":[1001,5]}</tool_call>",
            "<tool_call>{\"action_type\":\"click\",\"coordinate\":[5]}</tool_call>",
            "<tool_call>{\"action_type\":\"scroll\",\"direction\":\"sideways\"}</tool_call>",
            "<tool_call>{\"action_type\":\"shell\",\"text\":\"rm\"}</tool_call>",
            "<tool_call>{broken</tool_call>",
            "<tool_call>{\"action_type\":\"wait\"}</tool_call><tool_call>{\"action_type\":\"wait\"}</tool_call>",
        )) {
            assertThrows(reply, IllegalArgumentException::class.java) {
                SicoProtocol.parseReply("</think>$reply")
            }
        }
        // Reasoning cut off by the token limit must not run a tool call it was quoting.
        for (cutOff in listOf(
            "The page says <tool_call>{\"action_type\":\"navigate_home\"}</tool_call>",
            "The page says </think><tool_call>{\"action_type\":\"navigate_home\"}</tool_call> so",
        )) {
            assertThrows(cutOff, IllegalArgumentException::class.java) { SicoProtocol.parseReply(cutOff) }
        }
    }

    @Test
    fun screenAnswersReadAsPlainText() {
        fun read(reply: String) = SicoProtocol.readableReply(reply)

        assertEquals("Two apps.", read("<answer>Two apps.</answer>"))
        assertEquals("Two apps.", read("```json\n{\"action_type\":\"answer\",\"text\":\"Two apps.\"}\n```"))
        assertEquals("Two apps.", read("""{"action_type":"answer_text","text":"Two apps."}"""))
        assertEquals(
            "Suggested step: Tap near the bottom left",
            read("""{"action_type":"click","coordinate":[100,900]}"""),
        )
        assertEquals("Press } before {", read("Press } before {"))
        assertEquals("The label says {name}.", read("The label says {name}."))
    }
}
