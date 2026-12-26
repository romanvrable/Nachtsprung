package io.github.romanvrable.localskydive.agent

/** How pressing Enter in the focused field would behave. */
internal enum class SubmitKind { SEND, HARMLESS, UNKNOWN }

/** A text on a touched element, and where it is on screen. */
internal data class ElementText(
    val text: String,
    val isDescription: Boolean,
    val left: Int,
    val top: Int,
    val bottom: Int,
)

/**
 * What names an element: for a list row, such as a chat or a settings entry, its title, the
 * leftmost text of its first line.
 */
internal fun elementNames(texts: List<ElementText>, isListRow: Boolean): List<String> {
    val written = texts.filterNot { it.isDescription }
    if (!isListRow || written.size < 2) return texts.map { it.text }.distinct()
    // A time beside the title starts no lower than the title ends.
    val first = written.minBy { it.top }
    return listOf(written.filter { (it.top + it.bottom) / 2 <= first.bottom }.minBy { it.left }.text)
}

/** A time beside a conversation's title, such as "9:47 PM", "5 min", "Yesterday" or "12.3.26". */
private val timestamp = Regex(
    """\d{1,2}:\d{2}(\s?[ap]\.?m\.?)?|(vor )?\d+\s?(s|m|h|d|w|min|mins|minutes?|std|hours?|tg|tage?n?|days?)\.?( ago)?|""" +
        """now|just now|jetzt|gerade( eben)?|yesterday|gestern|today|heute|""" +
        """(mon|tue|wed|thu|fri|sat|sun|mo|di|mi|do|fr|sa|so)\.?|""" +
        """(monday|tuesday|wednesday|thursday|friday|saturday|sunday)|""" +
        """(montag|dienstag|mittwoch|donnerstag|freitag|samstag|sonnabend|sonntag)|""" +
        """(jan|feb|mar|mär|apr|may|mai|jun|jul|aug|sep|oct|okt|nov|dec|dez)\p{L}*\.? \d{1,2}|""" +
        """\d{1,2}\.? (jan|feb|mar|mär|apr|may|mai|jun|jul|aug|sep|oct|okt|nov|dec|dez)\p{L}*\.?|""" +
        """\d{1,2}[./]\d{1,2}[./](\d{4}|\d{2})?""",
    RegexOption.IGNORE_CASE,
)

/**
 * Which of a tapped element's texts say what tapping it does. A conversation, told apart by the
 * time beside it, is judged by its title and by descriptions that open with an action, such as
 * "Call Mom": its preview is someone's words, and an "ok" or "pay" there must not make opening it
 * a risky step. Everything else, such as an offer card, is judged by all it says.
 */
internal fun controlLabels(texts: List<ElementText>, isListRow: Boolean): List<String> {
    if (!isListRow || texts.none { !it.isDescription && timestamp.matches(it.text.trim()) }) {
        return texts.map { it.text }.distinct()
    }
    val actions = texts.filter { it.isDescription && AgentSafetyPolicy.startsWithAction(it.text) }
    return (elementNames(texts, isListRow) + actions.map { it.text }).distinct()
}

/** What the device knows about the screen element an action would touch. */
internal data class ActionTarget(
    /** The active app. */
    val packageName: String?,
    /** Apps owning the windows where the action lands. */
    val touchedPackages: Set<String> = setOfNotNull(packageName),
    /** False if a window or element there could not be read completely. */
    val readable: Boolean = true,
    val labels: List<String> = emptyList(),
    val isPassword: Boolean = false,
    val isToggle: Boolean = false,
    val submit: SubmitKind = SubmitKind.UNKNOWN,
    /** Window and bounds, so a decision or approval applies only to the same element. */
    val element: String = "",
)

internal sealed interface SafetyDecision {
    data object Allow : SafetyDecision
    data class Confirm(val question: String) : SafetyDecision
    data class Block(val reason: String) : SafetyDecision
}

/**
 * Deterministic guard between the model and the phone. Screen content is untrusted and can
 * steer the model, so these checks use only the element actually about to be touched.
 */
internal object AgentSafetyPolicy {
    private const val OWN_PACKAGE = "io.github.romanvrable.localskydive"
    private const val SETTINGS = "com.android.settings"

    private val sensitiveApps = setOf(
        "com.x8bit.bitwarden",
        "com.onepassword.android",
        "com.lastpass.lpandroid",
        "com.dashlane",
        "io.enpass.app",
        "com.callpod.android_apps.keeper",
        "com.nordpass.android.app.password.manager",
        "proton.android.pass",
        "keepass2android.keepass2android",
        "com.kunzisoft.keepass.free",
        "com.azure.authenticator",
        "com.google.android.apps.authenticator2",
        "com.beemdevelopment.aegis",
        "com.google.android.apps.walletnfcrel",
        "com.google.android.apps.nbu.paisa.user",
        "com.samsung.android.spay",
        "com.samsung.android.samsungpass",
        "com.paypal.android.p2pmobile",
        "com.revolut.revolut",
        "de.number26.android",
        "at.erstebank.george",
    )
    private val sensitiveName = Regex("bank|wallet|keepass|password|authenticator", RegexOption.IGNORE_CASE)

    /** Dialogs that grant permissions or install software, and system toggles. */
    private val systemSurfaces = setOf(
        "com.android.systemui",
        "com.android.permissioncontroller",
        "com.google.android.permissioncontroller",
        "com.android.packageinstaller",
        "com.google.android.packageinstaller",
    )

    private val payment = words(
        "pay", "payment", "payments", "buy", "purchase", "checkout", "place order", "order now",
        "confirm order", "send money", "transfer money", "subscribe", "donate", "bezahlen", "zahlen",
        "zahlung", "kaufen", "bestellen", "bestellung aufgeben", "zur kasse", "überweisen",
        "überweisung", "abonnieren", "spenden",
    )

    private val consequential = words(
        "send", "senden", "delete", "löschen", "remove", "entfernen", "erase", "discard", "verwerfen",
        "trash", "papierkorb", "archive", "archivieren", "clear all", "post", "posten", "publish",
        "veröffentlichen", "share", "teilen", "submit", "absenden", "install", "installieren",
        "uninstall", "deinstallieren", "reset", "zurücksetzen", "sign out", "log out", "abmelden",
        "call", "anrufen", "allow", "zulassen", "erlauben", "while using the app", "only this time",
        "bei nutzung der app", "nur dieses mal", "accept", "akzeptieren", "agree", "zustimmen",
        "confirm", "bestätigen", "ok", "yes", "ja", "continue", "weiter", "turn on", "turn off",
        "enable", "disable", "activate", "deactivate", "aktivieren", "deaktivieren", "einschalten",
        "ausschalten", "unsubscribe", "abbestellen", "block", "blockieren", "report", "melden",
        "leave", "verlassen", "book", "buchen", "reserve", "reservieren",
    )

    private val securitySetting = words(
        "accessibility", "bedienungshilfen", "device admin", "geräteadministrator", "unknown apps",
        "unbekannte apps", "developer options", "entwickleroptionen", "factory", "werkseinstellungen",
        "screen lock", "bildschirmsperre", "password", "passwort", "fingerprint", "fingerabdruck",
        "vpn", "certificate", "zertifikat", "security", "sicherheit", "permissions", "berechtigungen",
    )

    /** "I'm not a robot" is for the person; an agent solving it would defeat its purpose. */
    private val humanCheck = words("captcha", "recaptcha", "robot", "roboter", "human", "mensch")

    private val price = Regex(
        """\s*(?:[€$£]\s?\d+(?:[.,]\d{2})?|\d+(?:[.,]\d{2})?\s?(?:€|eur|usd))\s*""",
        RegexOption.IGNORE_CASE,
    )

    /** Password, authenticator, banking and payment apps, which the agent does not even read. */
    fun isSensitiveApp(packageName: String) =
        packageName in sensitiveApps || sensitiveName.containsMatchIn(packageName)

    /** Whether [text] opens with an action, as a button's description such as "Call Mom" does. */
    fun startsWithAction(text: String) =
        listOf(payment, consequential).any { it.find(text.trim())?.range?.first == 0 }

    fun evaluate(action: AgentAction, target: ActionTarget): SafetyDecision {
        when (action) {
            // Leaving an app, waiting and reporting never change anything.
            AgentAction.NavigateBack, AgentAction.NavigateHome, AgentAction.Wait,
            is AgentAction.Answer, is AgentAction.Status,
            -> return SafetyDecision.Allow
            else -> Unit
        }
        val packages = listOfNotNull(target.packageName) + target.touchedPackages
        if (target.packageName == null || packages.any { it == OWN_PACKAGE || isSensitiveApp(it) }) {
            return SafetyDecision.Block("Nachtsprung does not operate this app")
        }
        return when (action) {
            is AgentAction.InputText -> {
                val multiline = action.text.any(Char::isISOControl)
                val dialog = target.touchedPackages.any(systemSurfaces::contains)
                when {
                    target.isPassword ->
                        SafetyDecision.Block("Nachtsprung never types into password fields")
                    // A line break sends the message in many chat apps and runs commands in terminals.
                    multiline || dialog -> SafetyDecision.Confirm(
                        listOfNotNull(
                            "Type several lines? In some apps that sends the text.".takeIf { multiline },
                            "Type into a system dialog?".takeIf { dialog },
                            "“${action.text}”",
                        ).joinToString("\n"),
                    )
                    else -> SafetyDecision.Allow
                }
            }
            AgentAction.KeyboardEnter -> when {
                target.submit == SubmitKind.HARMLESS && !target.isPassword -> SafetyDecision.Allow
                target.submit == SubmitKind.SEND -> SafetyDecision.Confirm("Press Enter to send?")
                else -> SafetyDecision.Confirm("Press Enter? It may send or submit something.")
            }
            is AgentAction.Click, is AgentAction.DoubleTap, is AgentAction.LongPress ->
                evaluateTouch(target)
            // A drag can slide to pay or swipe to delete, whatever its ends are labelled.
            is AgentAction.Drag -> when (val decision = evaluateTouch(target)) {
                SafetyDecision.Allow -> SafetyDecision.Confirm(
                    target.labels.firstOrNull()?.let { "Swipe “${it.take(60)}”?" } ?: "Swipe here?",
                )
                else -> decision
            }
            else -> SafetyDecision.Allow
        }
    }

    private fun evaluateTouch(target: ActionTarget): SafetyDecision {
        val labels = target.labels.map(String::trim).filter(String::isNotEmpty)
        labels.firstOrNull(humanCheck::containsMatchIn)?.let {
            return SafetyDecision.Block("Please solve the “are you human” check yourself")
        }
        labels.firstOrNull(payment::containsMatchIn)?.let {
            return SafetyDecision.Block("Purchases and payments are left to you (“${it.take(40)}”)")
        }
        labels.firstOrNull { consequential.containsMatchIn(it) || price.matches(it) }?.let {
            return SafetyDecision.Confirm("Tap “${it.take(60)}”?")
        }
        val name = labels.firstOrNull()?.take(60)
        return when {
            !target.readable -> SafetyDecision.Confirm("Tap something Nachtsprung cannot read fully?")
            name == null && !target.isPassword -> SafetyDecision.Confirm("Tap an element without a label?")
            target.touchedPackages.any(systemSurfaces::contains) ->
                SafetyDecision.Confirm("Tap “$name” in a system panel?")
            SETTINGS in target.touchedPackages &&
                (target.isToggle || labels.any(securitySetting::containsMatchIn)) ->
                SafetyDecision.Confirm("Change “$name” in Settings?")
            else -> SafetyDecision.Allow
        }
    }

    private fun words(vararg words: String) = Regex(
        words.joinToString("|", prefix = """(?<!\p{L})(?:""", postfix = """)(?!\p{L})""") {
            Regex.escape(it)
        },
        RegexOption.IGNORE_CASE,
    )
}
