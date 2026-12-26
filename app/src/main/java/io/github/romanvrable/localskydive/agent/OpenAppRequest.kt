package io.github.romanvrable.localskydive.agent

/** "Open Maps and …" names an app that can be started directly instead of found step by step. */
internal object OpenAppRequest {
    private val pattern = Regex(
        """(?:(?:please|bitte)\s+)?(?:open|launch|start|öffne|starte)\s+(?:(?:the|die|den|das|der)\s+)?""" +
            """(.+?)(?:\s+app)?(?:\s+(?:and|und|then|dann)\b.*|[,.!].*)?""",
        setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
    )

    /** The label of the installed app the task asks to open, matched exactly. */
    fun match(task: String, labels: Collection<String>): String? {
        val name = pattern.matchEntire(task.trim())?.groupValues?.get(1) ?: return null
        return labels.firstOrNull { it.equals(name, ignoreCase = true) }
    }
}
