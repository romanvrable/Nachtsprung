package io.github.romanvrable.localskydive.agent

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AgentRunnerTest {
    private class FakeDevice(
        var targetOf: (AgentAction) -> ActionTarget = { ActionTarget(APP, labels = listOf("Settings")) },
        val approval: Approval = Approval.STOP,
        /** The grey level of the screen, by number of captures taken and actions performed. */
        val screen: (captures: Int, performed: Int) -> Int = { _, performed -> performed * 40 },
        val visible: Set<String> = setOf(APP),
    ) : AgentDevice {
        val performed = mutableListOf<AgentAction>()
        val questions = mutableListOf<String>()
        private var captures = 0

        override fun isLocked() = false
        override suspend fun capture() = ScreenCapture(
            ByteArray(1),
            1080,
            2400,
            APP,
            visible,
            ByteArray(ScreenCapture.THUMBNAIL_WIDTH * 240) { screen(captures, performed.size).toByte() },
        ).also { captures++ }
        override suspend fun target(action: AgentAction, screen: ScreenCapture) = targetOf(action)
        override suspend fun show(action: AgentAction, screen: ScreenCapture) = Unit
        override suspend fun perform(action: AgentAction, screen: ScreenCapture): String? {
            performed += action
            return null
        }
        override suspend fun settle(before: ScreenCapture, patienceMillis: Long) = Unit
        override suspend fun confirm(question: String, action: AgentAction, screen: ScreenCapture): Approval {
            questions += question
            return approval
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
    fun stoppingAtAnApprovalActsOnNothing() {
        val device = FakeDevice(targetOf = { ActionTarget(APP, labels = listOf("Send")) })
        val (outcome, _) = run(device, listOf(reply("Send it.", tap)))
        assertTrue(outcome is AgentOutcome.Stopped)
        assertTrue(device.performed.isEmpty())
    }

    @Test
    fun skippingAStepTellsTheModelAndContinues() {
        val device = FakeDevice(
            targetOf = { ActionTarget(APP, labels = listOf("Delete")) },
            approval = Approval.SKIP,
        )
        val (outcome, prompts) = run(device, listOf(reply("Delete it.", tap), reply("Done.", done)))
        assertEquals(AgentOutcome.Completed("Done."), outcome)
        assertTrue(device.performed.isEmpty())
        assertTrue(prompts[1], prompts[1].contains("Delete it. (the user declined this step"))
    }

    @Test
    fun doesNotAskTwiceForADeclinedStep() {
        val device = FakeDevice(
            targetOf = { ActionTarget(APP, labels = listOf("Delete")) },
            approval = Approval.SKIP,
        )
        run(device, listOf(reply("Delete it.", tap), reply("Delete it.", tap), reply("Done.", done)))
        assertEquals(1, device.questions.size)
        assertTrue(device.performed.isEmpty())
    }

    @Test
    fun doesNotActWhenAnotherAppAppeared() {
        var checks = 0
        val device = FakeDevice(targetOf = {
            if (checks++ == 0) ActionTarget("com.example.dialog") else ActionTarget(APP, labels = listOf("Wi-Fi"))
        })
        run(device, listOf(reply("Tap.", tap), reply("Done.", done)))
        assertTrue(device.performed.isEmpty())
    }

    @Test
    fun doesNotActWhenTheScreenChangedUnderTheTapWhileThinking() {
        // The list scrolls between the first capture and the check just before tapping.
        val device = FakeDevice(screen = { captures, _ -> if (captures == 1) 200 else 0 })
        run(device, listOf(reply("Tap.", tap), reply("Done.", done)))
        assertTrue(device.performed.isEmpty())
    }

    @Test
    fun givesUpWhenTheScreenKeepsChanging() {
        val device = FakeDevice(screen = { captures, _ -> captures * 40 % 256 })
        val (outcome, _) = run(device, listOf(reply("Tap.", tap)))
        assertEquals(AgentOutcome.Stopped("The screen keeps changing"), outcome)
        assertTrue(device.performed.isEmpty())
    }

    @Test
    fun neverShowsTheModelABankingOrPasswordScreen() {
        val device = FakeDevice(visible = setOf(APP, "com.x8bit.bitwarden"))
        val (outcome, prompts) = run(device, listOf(reply("Tap.", tap)))
        assertTrue(outcome is AgentOutcome.Stopped)
        assertTrue(prompts.isEmpty())
    }

    @Test
    fun tellsTheModelWhenItsStepChangedNothingAndGivesUp() {
        val device = FakeDevice(screen = { _, _ -> 0 })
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
                ActionTarget(APP, labels = listOf(if (action is AgentAction.Click) "Send" else "Message"))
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

    @Test
    fun comparisonIgnoresWhatOurOwnPanelCovers() {
        val panel = ScreenArea(500, 300, 1080, 600)
        fun picture(changedRows: IntRange, covered: ScreenArea? = null) = ScreenCapture(
            ByteArray(1),
            1080,
            2400,
            APP,
            setOf(APP),
            // Cells are 10 px, so rows 35 to 50 lie inside the panel and row 100 below it.
            ByteArray(ScreenCapture.THUMBNAIL_WIDTH * 240) { index ->
                val inside = index / ScreenCapture.THUMBNAIL_WIDTH in changedRows &&
                    index % ScreenCapture.THUMBNAIL_WIDTH >= 60
                if (inside) 200.toByte() else 0
            },
            listOfNotNull(covered),
        )
        val before = picture(IntRange.EMPTY)

        assertTrue(picture(35..50, panel).looksLike(before))
        assertFalse(picture(35..50).looksLike(before))
        assertFalse(picture(100..100, panel).looksLike(before))
    }

    private companion object {
        const val APP = "com.android.launcher"
    }
}
