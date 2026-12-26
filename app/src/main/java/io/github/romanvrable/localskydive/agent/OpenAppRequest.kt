package io.github.romanvrable.localskydive.agent

/** "Open Maps and …" names an app that can be started directly instead of found step by step. */
internal object OpenAppRequest {
    private val pattern = Regex(
        """(?:(?:please|bitte)\s+)?(?:open|launch|start|öffne|starte)\s+(?:(?:the|die|den|das|der)\s+)?""" +
            """(.+?)(?:\s+app)?(?:\s+(?:please|bitte))?(\s+(?:and|und|then|dann)\b.*|[,.!].*)?""",
        setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
    )

    /** [onlyOpening] when the task asks for nothing beyond opening the app. */
    data class Match(val label: String, val onlyOpening: Boolean)

    /** The label of the installed app the task asks to open, matched exactly. */
    fun match(task: String, labels: Collection<String>): Match? {
        val match = pattern.matchEntire(task.trim()) ?: return null
        val name = match.groupValues[1]
        val label = labels.firstOrNull { it.equals(name, ignoreCase = true) } ?: return null
        return Match(label, onlyOpening = match.groupValues[2].none(Char::isLetterOrDigit))
    }
}
