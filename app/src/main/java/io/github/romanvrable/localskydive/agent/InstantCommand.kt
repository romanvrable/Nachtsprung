package io.github.romanvrable.localskydive.agent

/**
 * Requests Android can carry out directly, without the model. Only a whole request matches, so
 * anything with a follow-up, such as "open Clock and start the stopwatch", still goes to the model.
 */
internal sealed interface InstantCommand {
    data class Torch(val on: Boolean) : InstantCommand
    data class Timer(val seconds: Int) : InstantCommand
    data class Alarm(val hour: Int, val minute: Int) : InstantCommand
    data class SettingsPage(val page: Page) : InstantCommand
    data object Home : InstantCommand
    data object Notifications : InstantCommand
    data object Screenshot : InstantCommand
    data object Back : InstantCommand
    data class Scroll(val down: Boolean) : InstantCommand

    enum class Page { ALL, WIFI, BLUETOOTH, DISPLAY, SOUND, BATTERY, LOCATION, AIRPLANE, HOTSPOT, NFC }

    companion object {
        fun parse(task: String): InstantCommand? {
            val text = task.lowercase()
                .replace(politeness, " ")
                .replace(Regex("""[.!?,]+(\s|$)"""), " ")
                .replace(Regex("""\s+"""), " ")
                .trim()
            return torch(text) ?: timer(text) ?: alarm(text) ?: settings(text) ?: other(text)
        }

        private val politeness =
            Regex("""\b(please|bitte|can you|could you|would you|kannst du|hey|okay|ok)\b""")

        private const val TORCH = """(?:the |die )?(?:flash ?light|torch|taschenlampe)"""

        private fun torch(text: String): InstantCommand? {
            val patterns = listOf(
                """(?:turn|switch) (on|off) $TORCH""",
                """(?:turn|switch) $TORCH (on|off)""",
                """$TORCH (on|off|an|ein|aus)""",
                """(?:schalte?|mach) $TORCH (an|ein|aus)""",
                """(enable|activate|open|start|disable|deactivate) $TORCH""",
            )
            val word = patterns.firstNotNullOfOrNull { Regex(it).matchEntire(text) }
                ?.groupValues?.get(1) ?: return null
            return Torch(word !in setOf("off", "aus", "disable", "deactivate"))
        }

        private val numberWords = mapOf(
            "a" to 1, "an" to 1, "one" to 1, "two" to 2, "three" to 3, "four" to 4, "five" to 5,
            "six" to 6, "seven" to 7, "eight" to 8, "nine" to 9, "ten" to 10, "eleven" to 11,
            "twelve" to 12, "fifteen" to 15, "twenty" to 20, "thirty" to 30, "forty" to 40,
            "forty five" to 45, "sixty" to 60, "ninety" to 90, "einen" to 1, "eine" to 1,
            "zwei" to 2, "drei" to 3, "fünf" to 5, "zehn" to 10,
        )
        private val number = """(\d{1,5}|${numberWords.keys.sortedByDescending { it.length }.joinToString("|")})"""
        private const val UNIT = """(seconds?|secs?|sekunden?|minutes?|mins?|minuten?|hours?|hrs?|stunden?)"""
        private val amount = Regex("""$number[ -]?$UNIT""")
        private val duration = """((?:$number[ -]?$UNIT(?: and | und | )?){1,3})"""

        private fun timer(text: String): InstantCommand? {
            val patterns = listOf(
                """(?:set|start|create|make) (?:a |an )?$duration ?timer""",
                """(?:(?:set|start|create|make) )?(?:a |an )?timer (?:for |of )?$duration""",
                """(?:stelle?|starte) (?:einen |den )?timer (?:auf |für )?$duration""",
                """$duration ?timer""",
            )
            val spoken = patterns.firstNotNullOfOrNull { Regex(it).matchEntire(text) }
                ?.groupValues?.get(1) ?: return null
            val seconds = amount.findAll(spoken).sumOf { match ->
                val count = match.groupValues[1].toIntOrNull() ?: numberWords.getValue(match.groupValues[1])
                val unit = match.groupValues[2]
                count.toLong() * when {
                    unit.startsWith("h") || unit.startsWith("stunde") -> 3600
                    unit.startsWith("m") -> 60
                    else -> 1
                }
            }
            return if (seconds in 1..86_400) Timer(seconds.toInt()) else null
        }

        private fun alarm(text: String): InstantCommand? {
            val time = """(\d{1,2})(?:[:.h](\d{2}))? ?(a\.?m\.?|p\.?m\.?|uhr|o'?clock)?"""
            val patterns = listOf(
                """(?:(?:set|create) )?(?:an |a )?alarm (?:for |at )$time""",
                """wake me(?: up)? at $time""",
                """(?:stelle? )?(?:einen |den )?wecker (?:auf |für |um )$time""",
                """wecke? mich um $time""",
            )
            val match = patterns.firstNotNullOfOrNull { Regex(it).matchEntire(text) } ?: return null
            var hour = match.groupValues[1].toInt()
            val minute = match.groupValues[2].toIntOrNull() ?: 0
            val half = match.groupValues[3].replace(".", "")
            if (half == "am" || half == "pm") {
                if (hour !in 1..12) return null
                hour %= 12
                if (half == "pm") hour += 12
            }
            return if (hour in 0..23 && minute in 0..59) Alarm(hour, minute) else null
        }

        private val pages = listOf(
            """wi ?-?fi|wlan""" to Page.WIFI,
            "bluetooth" to Page.BLUETOOTH,
            "display|screen" to Page.DISPLAY,
            "sound|volume|ton" to Page.SOUND,
            "battery|akku" to Page.BATTERY,
            "location|standort" to Page.LOCATION,
            "airplane mode|flight mode|flugmodus" to Page.AIRPLANE,
            "hotspot" to Page.HOTSPOT,
            "nfc" to Page.NFC,
        )

        private fun settings(text: String): InstantCommand? {
            val verb = """(?:open|show|go to|take me to|öffne|zeige?|starte)(?: me| mir)?(?: my| the| die| meine)?"""
            if (Regex("""$verb (?:settings|einstellungen)""").matches(text)) return SettingsPage(Page.ALL)
            return pages.firstOrNull { (names, _) ->
                Regex("""$verb (?:$names)[ -]?(?:settings|einstellungen)""").matches(text)
            }?.let { SettingsPage(it.second) }
        }

        private fun other(text: String): InstantCommand? = when {
            Regex("""(?:go|take me) (?:to )?(?:the )?home(?: screen)?""").matches(text) -> Home
            Regex("""(?:open|show)(?: me)?(?: my| the)? notifications""").matches(text) -> Notifications
            Regex("""(?:take|make|grab) (?:a )?screenshot""").matches(text) -> Screenshot
            Regex("""(?:go|navigate) back|(?:geh(?:e)? )?zurück""").matches(text) -> Back
            Regex("""scroll (?:down|nach unten|runter)|(?:nach unten|runter) scrollen""").matches(text) -> Scroll(true)
            Regex("""scroll (?:up|nach oben|hoch|rauf)|(?:nach oben|hoch|rauf) scrollen""").matches(text) -> Scroll(false)
            else -> null
        }
    }
}
