package io.github.romanvrable.localskydive.agent

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StepRunnerTest {
    /** A screen showing [visible] labels; tapping the search box and typing reveals [searchable]. */
    private class Phone(
        private val visible: Set<String>,
        private val searchable: Set<String> = emptySet(),
        private val hasSearch: Boolean = true,
        private val labels: (String) -> List<String> = { listOf(it) },
        /** How many polls the search box takes to get focus. */
        private var focusDelay: Int = 0,
        /** How many levels the app was left below the screen that shows [visible]. */
        private var depth: Int = 0,
        /** The screen already shows this, such as that person's chat. */
        private val open: String? = null,
    ) : AgentDevice, LabelFinder {
        val performed = mutableListOf<String>()
        private var typed = false
        private val points = mutableMapOf<ScreenPoint, String>()

        private fun at(name: String): ScreenPoint {
            points.entries.firstOrNull { it.value == name }?.let { return it.key }
            return ScreenPoint(10 + points.size * 50, 500).also { points[it] = name }
        }

        override fun isLocked() = false
        override suspend fun capture() = ScreenCapture(
            ByteArray(1), 1080, 2400, APP, setOf(APP),
            ByteArray(ScreenCapture.THUMBNAIL_WIDTH * 240),
        )
        override suspend fun target(action: AgentAction, screen: ScreenCapture): ActionTarget {
            val name = (action as? AgentAction.Click)?.let { points[it.point] }
            return ActionTarget(APP, labels = name?.let(labels).orEmpty())
        }
        override suspend fun show(action: AgentAction, screen: ScreenCapture) = Unit
        override suspend fun perform(action: AgentAction, screen: ScreenCapture): String? {
            if (action is AgentAction.Click && points[action.point] == "Up") depth--
            performed += when (action) {
                is AgentAction.Click -> "tap ${points[action.point]}"
                is AgentAction.InputText -> "type ${action.text}".also { typed = true }
                else -> action.toString()
            }
            return null
        }
        override suspend fun settle(before: ScreenCapture, patienceMillis: Long) = Unit
        override suspend fun confirm(question: String, action: AgentAction, screen: ScreenCapture) = Approval.STOP

        override suspend fun glance() = capture()
        override suspend fun calm() = Unit
        override suspend fun isOpen(label: String, screen: ScreenCapture) = label == open
        override suspend fun find(label: String, screen: ScreenCapture) =
            label.takeIf { depth == 0 && (it in visible || (typed && it in searchable)) }?.let(::at)
        override suspend fun findSearch(screen: ScreenCapture) = if (hasSearch && depth == 0) at("Search") else null
        override suspend fun findUp(screen: ScreenCapture) = if (depth > 0) at("Up") else null
        override suspend fun readySearch(screen: ScreenCapture): Boolean {
            if (focusDelay > 0) {
                focusDelay--
                return false
            }
            performed += "select old query"
            return true
        }
    }

    private fun run(phone: Phone, vararg targets: String, goThere: Boolean = true): Pair<AgentOutcome?, List<String>> {
        val done = mutableListOf<String>()
        val runner = StepRunner(phone, phone, pollMillis = 0, patience = 3)
        val steps = targets.map { StepPlan.Step(it, goThere) }
        val outcome = runBlocking { runner.run(steps, done, {}, {}, appOpened = true) }
        return outcome to done
    }

    @Test
    fun tapsEachNamedThingInTurn() {
        val phone = Phone(visible = setOf("Display", "Dark theme"))
        val (outcome, _) = run(phone, "Display", "Dark theme")
        assertEquals(AgentOutcome.Done("Tapped “Dark theme”"), outcome)
        assertEquals(listOf("tap Display", "tap Dark theme"), phone.performed)
    }

    @Test
    fun usesTheAppsSearchForWhatIsNotInView() {
        val phone = Phone(visible = emptySet(), searchable = setOf("Mom"), focusDelay = 1)
        val (outcome, done) = run(phone, "Mom")
        assertEquals(AgentOutcome.Done("Tapped “Mom”"), outcome)
        // Typed only once the search box had focus, replacing any old query.
        assertEquals(listOf("tap Search", "select old query", "type Mom", "tap Mom"), phone.performed)
        assertEquals(listOf("Searched for “Mom”.", "Tapped “Mom”."), done)
    }

    @Test
    fun doesNotTapWhatItIsAskedToGoToAndIsAlreadyOpen() {
        val phone = Phone(visible = setOf("Mom"), open = "Mom")
        val (outcome, _) = run(phone, "Mom")
        assertEquals(AgentOutcome.Done("“Mom” is already open"), outcome)
        assertTrue(phone.performed.isEmpty())
        // Asked to tap it, it does.
        val (tapped, _) = run(phone, "Mom", goThere = false)
        assertEquals(AgentOutcome.Done("Tapped “Mom”"), tapped)
    }

    @Test
    fun goesUpFromAnotherScreenOfTheOpenedApp() {
        // Such as an app that comes back inside another chat.
        val phone = Phone(visible = setOf("Mom"), hasSearch = false, depth = 2)
        val (outcome, done) = run(phone, "Mom")
        assertEquals(AgentOutcome.Done("Tapped “Mom”"), outcome)
        assertEquals(listOf("tap Up", "tap Up", "tap Mom"), phone.performed)
        assertEquals(listOf("Went back.", "Went back.", "Tapped “Mom”."), done)
    }

    @Test
    fun handsOverToTheModelWithWhatItDid() {
        val phone = Phone(visible = setOf("Chats"), hasSearch = false)
        val (outcome, done) = run(phone, "Chats", "Mom")
        assertNull(outcome)
        assertEquals(listOf("Tapped “Chats”."), done)
    }

    @Test
    fun keepsTheSafetyChecks() {
        val phone = Phone(visible = setOf("Pay now"))
        val (outcome, _) = run(phone, "Pay now")
        assertTrue(outcome is AgentOutcome.Stopped)
        assertTrue(phone.performed.isEmpty())
    }

    private companion object {
        const val APP = "com.example.chat"
    }
}
