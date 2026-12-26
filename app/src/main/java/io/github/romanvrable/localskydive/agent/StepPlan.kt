package io.github.romanvrable.localskydive.agent

/**
 * A request that only names what to tap, such as "open WhatsApp and go to the chat with Mom".
 * Its steps can be found on screen by their text, without the model. Anything more, such as
 * writing a message, is left to the model.
 */
internal data class StepPlan(
    /** The installed app to open first, or null to stay on the screen in front. */
    val app: String?,
    val targets: List<Step>,
) {
    /**
     * One thing to reach. [goThere] if asked to go to it, which what is already open satisfies,
     * rather than to tap it.
     */
    data class Step(val name: String, val goThere: Boolean)

    companion object {
        private const val GO =
            """(?:go to|goto|navigate to|open|tap(?: on)?|click(?: on)?|press(?: on)?|select|show(?: me)?|choose|""" +
                """geh(?:e)? (?:zu|zum|zur|in|auf)|öffne|tippe(?: auf)?|klicke?(?: auf)?|drücke?(?: auf)?|""" +
                """wähle|zeig(?:e)?(?: mir)?)"""
        private val tapVerb = Regex("""^(?:tap|click|press|select|choose|tipp|klick|drück|wähl)""", RegexOption.IGNORE_CASE)
        private val furtherWords =
            Regex("""^\s*(?:,|(?:and|then|und|dann|danach)\b)""", RegexOption.IGNORE_CASE)
        private val verbStart = Regex(
            """^(?:go|goto|navigate|open|tap|click|press|select|show|choose|""" +
                """geh|gehe|öffne|tippe|klick|klicke|drück|drücke|wähle|zeig|zeige|launch|start|starte)\b""",
            RegexOption.IGNORE_CASE,
        )
        private val separator =
            Regex("""\s*(?:,\s*)?\b(?:and then|and|then|und dann|und|dann|danach)\b\s+|\s*,\s*""", RegexOption.IGNORE_CASE)
        private val politeness = Regex(
            """\b(?:please|bitte|can you|could you|would you|kannst du|hey)\b""",
            RegexOption.IGNORE_CASE,
        )
        private val openApp = Regex("""(?:open|launch|start|go to|öffne|starte|geh(?:e)? zu) (.+)""", RegexOption.IGNORE_CASE)
        private val inApp = listOf(
            Regex("""$GO (.+) (?:in|on) (.+)""", RegexOption.IGNORE_CASE),
            Regex("""$GO (.+) (?:in|auf|bei) (.+)""", RegexOption.IGNORE_CASE),
        )
        private val tap = Regex("""$GO (.+)""", RegexOption.IGNORE_CASE)
        private val leading = Regex(
            """^(?:(?:the|my|a|den|die|das|dem|der|meinen|meine|meinem|einen|eine) )+""",
            RegexOption.IGNORE_CASE,
        )
        private val named = Regex(
            """^(?:(?:chat|conversation|contact|group|unterhaltung|kontakt|gruppe)""" +
                """(?: (?:with|of|from|for|named|called|mit|von|namens))? )+""",
            RegexOption.IGNORE_CASE,
        )
        private val trailing = Regex(""" (?:chat|conversation|button|tab|page|menu|aus|an)$""", RegexOption.IGNORE_CASE)

        /** A second instruction joined on, rather than a name such as "Network and internet". */
        private val joined = Regex(
            """\b(?:and|then|und|dann)\b.*\b(?:send|write|type|reply|answer|tell|say|ask|call|search|find|""" +
                """delete|buy|pay|order|mute|turn|enable|disable|toggle|switch|add|remove|make|set|change|play|""" +
                """pause|stop|start|download|install|share|forward|copy|save|mark|archive|block|report|join|""" +
                """leave|book|check|read|scroll|swipe|go|schreib\w*|sende\w*|schick\w*|antworte\w*|sag\w*|""" +
                """ruf\w*|such\w*|lösch\w*|kauf\w*|bezahl\w*|stell\w*|mach\w*|schalt\w*|füg\w*|entfern\w*|""" +
                """spiel\w*|teil\w*|speicher\w*|markier\w*|lies|lese|scroll\w*)\b""",
            RegexOption.IGNORE_CASE,
        )

        /** Words that describe something to pick rather than name it. */
        private val descriptive = Regex(
            """\b(?:if|wenn|latest|newest|last|first|second|third|from|neueste\w*|letzte\w*|erste\w*|zweite\w*|von|""" +
                """specific|certain|particular|bestimmt\w*|some|any|that|which|who)\b""",
            RegexOption.IGNORE_CASE,
        )

        fun parse(task: String, apps: Collection<String>): StepPlan? {
            val text = task.replace(politeness, " ")
                .replace(Regex("""\s+"""), " ")
                .trim()
                .trimEnd('.', '!', '?')
                .trim()
            val clauses = clauses(text)
            fun app(name: String): String? {
                val wanted = name.removeSuffix(" app").trim()
                return apps.firstOrNull { it.equals(wanted, ignoreCase = true) }
            }
            var app: String? = null
            var rest = clauses
            openApp.matchEntire(clauses.first())?.let { match ->
                val opened = match.groupValues[1].replace(leading, "")
                app = app(opened)
                if (app != null) {
                    rest = clauses.drop(1)
                } else if (apps.any { goesOnAfter(opened, it) }) {
                    return null
                }
            }
            if (app == null && rest.size == 1) {
                for (pattern in inApp) {
                    val match = pattern.matchEntire(rest.first()) ?: continue
                    val found = app(match.groupValues[2]) ?: continue
                    return step(rest.first(), match.groupValues[1])?.let { StepPlan(found, listOf(it)) }
                }
            }
            if (rest.isEmpty()) return null
            val targets = rest.map { clause ->
                step(clause, tap.matchEntire(clause)?.groupValues?.get(1) ?: return null) ?: return null
            }
            return StepPlan(app, targets)
        }

        private fun step(clause: String, spoken: String): Step? =
            target(spoken)?.let { Step(it, goThere = !tapVerb.containsMatchIn(clause)) }

        /** Whether [opened] is [app] with a further instruction, as in "Notes and jot down milk". */
        private fun goesOnAfter(opened: String, app: String) =
            opened.startsWith(app, ignoreCase = true) && furtherWords.containsMatchIn(opened.drop(app.length))

        /** Splits at "and"/"then" only where a new instruction starts, so names keep their "and". */
        private fun clauses(text: String): List<String> {
            val clauses = mutableListOf<String>()
            var start = 0
            for (match in separator.findAll(text)) {
                val rest = text.substring(match.range.last + 1)
                if (!verbStart.containsMatchIn(rest)) continue
                clauses += text.substring(start, match.range.first).trim()
                start = match.range.last + 1
            }
            clauses += text.substring(start).trim()
            return clauses
        }

        private fun target(spoken: String): String? {
            val name = spoken.trim()
                .replace(leading, "")
                .replace(named, "")
                .replace(trailing, "")
                .trim(' ', '"', '“', '”', '„', '\'', '‘', '’')
            val words = name.split(' ').size
            return name.takeIf {
                it.isNotEmpty() && words <= 5 && !joined.containsMatchIn(it) && !descriptive.containsMatchIn(it)
            }
        }
    }
}
