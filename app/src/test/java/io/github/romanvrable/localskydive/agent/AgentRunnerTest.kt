package io.github.romanvrable.localskydive.agent

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AgentRunnerTest {
    private class FakeDevice(
        var targetOf: (AgentAction) -> ActionTarget = { ActionTarget(APP, listOf("Settings")) },
        val approve: Boolean = false,
        /** Screen contents after each performed action. */
        val screenAfter: (Int) -> Byte = { it.toByte() },
    ) : AgentDevice {
        val performed = mutableListOf<AgentAction>()
        val questions = mutableListOf<String>()

        override fun isLocked() = false
        override suspend fun capture() = ScreenCapture(
            ByteArray(1),
            1080,
            2400,
            APP,
            ByteArray(100) { (screenAfter(performed.size) * 40).toByte() },
        )
        override suspend fun target(action: AgentAction, screen: ScreenCapture) = targetOf(action)
        override suspend fun perform(action: AgentAction, screen: ScreenCapture): String? {
            performed += action
            return null
        }
        override suspend fun settle() = Unit
        override suspend fun confirm(question: String): Boolean {
            questions += question
            return approve
        }
    }

    private fun reply(summary: String, action: String) =
        "thinking</think><summary>$summary</summary><tool_call>$action</tool_call>"

    private val tap = """{"action_type":"click","coordinate":[100,100]}"""
    private val done = """{"action_type":"status","goal_status":"complete"}"""

    private fun run(device: FakeDevice, replies: List<String>): Pair<AgentOutcome, List<String>> {
        val prompts = mutableListOf<String>()
        val queue = ArrayDeque(replies)
        val runner = AgentRunner(
            device,
            model = { prompt, _ ->
                prompts += prompt
                queue.removeFirstOrNull() ?: replies.last()
            },
        )
        return runBlocking { runner.run("Open Settings", {}, {}) } to prompts
    }

    @Test
    fun actsUntilTheTaskIsCompleteAndRemembersEachStep() {
        val device = FakeDevice()
        val (outcome, prompts) = run(
            device,
            listOf(
                reply("Open Settings.", tap),
                reply("Type the name.", """{"action_type":"input_text","text":"wifi"}"""),
                reply("Settings is open.", done),
            ),
        )
        assertEquals(AgentOutcome.Completed("Settings is open."), outcome)
        assertEquals(
            listOf(AgentAction.Click(ScreenPoint(100, 100)), AgentAction.InputText("wifi")),
            device.performed,
        )
        assertEquals("Task:\nOpen Settings\n\nHistory:\n1. Open Settings.\n2. Type the name.", prompts.last())
    }

    @Test
    fun declinedConfirmationStopsWithoutActing() {
        val device = FakeDevice(targetOf = { ActionTarget(APP, listOf("Send")) })
        val (outcome, _) = run(device, listOf(reply("Send it.", tap)))
        assertTrue(outcome is AgentOutcome.Stopped)
        assertTrue(device.performed.isEmpty())
    }

    @Test
    fun doesNotActWhenTheScreenChangedWhileThinking() {
        var checks = 0
        val device = FakeDevice(targetOf = {
            if (checks++ == 0) ActionTarget("com.example.dialog") else ActionTarget(APP, listOf("Settings"))
        })
        run(device, listOf(reply("Tap.", tap), reply("Tap again.", tap), reply("Done.", done)))
        assertEquals(1, device.performed.size)
    }

    @Test
    fun tellsTheModelWhenItsStepChangedNothingAndGivesUp() {
        val device = FakeDevice(screenAfter = { 0 })
        val replies = (1..5).map {
            reply("Tap $it.", """{"action_type":"click","coordinate":[${it * 100},100]}""")
        }
        val (outcome, prompts) = run(device, replies)
        assertEquals(AgentOutcome.Stopped("Nothing on screen is changing"), outcome)
        assertTrue(prompts[1], prompts[1].contains("1. Tap 1. (the screen did not change)"))
        assertEquals(4, device.performed.size)
    }

    @Test
    fun showsTheTypedTextWhenAskingToSend() {
        val device = FakeDevice(
            targetOf = { action ->
                ActionTarget(APP, listOf(if (action is AgentAction.Click) "Send" else "Message"))
            },
        )
        run(
            device,
            listOf(
                reply("Type.", """{"action_type":"input_text","text":"See you at 8"}"""),
                reply("Send.", tap),
            ),
        )
        assertEquals("Tap “Send”?\nNachtsprung typed: “See you at 8”", device.questions.single())
    }

    @Test
    fun stopsRepeatingTheSameStep() {
        val device = FakeDevice()
        val (outcome, _) = run(device, listOf(reply("Tap.", tap)))
        assertTrue(outcome is AgentOutcome.Stopped)
        assertEquals(3, device.performed.size)
    }

    @Test
    fun givesUpAfterTwoUnusableReplies() {
        val device = FakeDevice()
        val (outcome, prompts) = run(device, listOf("no action here"))
        assertTrue(outcome is AgentOutcome.Stopped)
        assertEquals(2, prompts.size)
        assertTrue(device.performed.isEmpty())
    }

    private companion object {
        const val APP = "com.android.launcher"
    }
}
