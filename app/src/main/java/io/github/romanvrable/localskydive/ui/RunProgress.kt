package io.github.romanvrable.localskydive.ui

/** What the run HUD shows, read from the runner's status and step lines. */
internal data class RunProgress(
    val step: Int = 0,
    val activity: String = "",
    val lastAction: String = "",
) {
    fun status(status: String): RunProgress {
        val match = stepStatus.matchEntire(status) ?: return copy(activity = status)
        return copy(
            step = match.groupValues[1].toInt(),
            activity = match.groupValues[2].replaceFirstChar(Char::uppercase),
        )
    }

    fun stepLine(line: String): RunProgress =
        copy(lastAction = line.trim().replaceFirst(stepNumber, ""))

    companion object {
        /** AgentRunner's step limit. */
        const val MAX_STEPS = 25
        private val stepStatus = Regex("""Step (\d+): (.*)""")
        private val stepNumber = Regex("""^\d+\.\s*""")
    }
}

/** Removes the model's name from messages meant for the user. */
internal fun plainMessage(message: String): String = message
    .replace("Sico's reply", "The reply")
    .replace("Sico", "Nachtsprung")
