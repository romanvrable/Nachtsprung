package io.github.romanvrable.localskydive.agent

/** How pressing Enter in the focused field would behave. */
internal enum class SubmitKind { SEND, HARMLESS, UNKNOWN }

/** What the device knows about the screen element an action would touch. */
internal data class ActionTarget(
    val packageName: String?,
    val labels: List<String> = emptyList(),
    val isPassword: Boolean = false,
    val submit: SubmitKind = SubmitKind.UNKNOWN,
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
    private val blockedPackages = setOf(
        "io.github.romanvrable.localskydive",
        "com.x8bit.bitwarden",
        "com.onepassword.android",
        "com.lastpass.lpandroid",
        "com.azure.authenticator",
        "com.google.android.apps.authenticator2",
        "com.google.android.apps.walletnfcrel",
        "com.samsung.android.spay",
        "com.paypal.android.p2pmobile",
        "com.revolut.revolut",
        "de.number26.android",
        "at.erstebank.george",
    )

    private val payment = words(
        "pay", "payment", "payments", "buy", "purchase", "checkout", "place order", "order now",
        "confirm order", "send money", "transfer money", "subscribe", "bezahlen", "zahlung",
        "kaufen", "bestellen", "bestellung aufgeben", "zur kasse", "überweisen", "abonnieren",
    )

    private val consequential = words(
        "send", "senden", "delete", "löschen", "remove", "entfernen", "erase", "discard",
        "verwerfen", "post", "posten", "publish", "veröffentlichen", "share", "teilen", "submit",
        "absenden", "install", "installieren", "uninstall", "deinstallieren", "reset",
        "zurücksetzen", "sign out", "log out", "abmelden", "call", "anrufen", "allow",
        "zulassen", "erlauben", "accept", "akzeptieren", "agree", "zustimmen", "confirm",
        "bestätigen", "unsubscribe", "abbestellen", "block", "blockieren",
    )

    private val price = Regex(
        """\s*(?:[€$£]\s?\d+(?:[.,]\d{2})?|\d+(?:[.,]\d{2})?\s?(?:€|eur|usd))\s*""",
        RegexOption.IGNORE_CASE,
    )

    fun evaluate(action: AgentAction, target: ActionTarget): SafetyDecision {
        when (action) {
            // Leaving an app, waiting and reporting never change anything.
            AgentAction.NavigateBack, AgentAction.NavigateHome, AgentAction.Wait,
            is AgentAction.Answer, is AgentAction.Status,
            -> return SafetyDecision.Allow
            else -> Unit
        }
        if (target.packageName == null || target.packageName in blockedPackages) {
            return SafetyDecision.Block("Nachtsprung does not operate this app")
        }
        return when (action) {
            is AgentAction.InputText -> if (target.isPassword) {
                SafetyDecision.Block("Nachtsprung never types into password fields")
            } else {
                SafetyDecision.Allow
            }
            AgentAction.KeyboardEnter -> when {
                target.submit == SubmitKind.HARMLESS && !target.isPassword -> SafetyDecision.Allow
                target.submit == SubmitKind.SEND -> SafetyDecision.Confirm("Press Enter to send?")
                else -> SafetyDecision.Confirm("Press Enter? It may send or submit something.")
            }
            is AgentAction.Click, is AgentAction.DoubleTap, is AgentAction.LongPress ->
                evaluateTouch(target, confirmUnlabeled = true)
            is AgentAction.Drag -> evaluateTouch(target, confirmUnlabeled = false)
            else -> SafetyDecision.Allow
        }
    }

    private fun evaluateTouch(target: ActionTarget, confirmUnlabeled: Boolean): SafetyDecision {
        val labels = target.labels.map(String::trim).filter(String::isNotEmpty)
        labels.firstOrNull(payment::containsMatchIn)?.let {
            return SafetyDecision.Block("Purchases and payments are left to you (“${it.take(40)}”)")
        }
        labels.firstOrNull { consequential.containsMatchIn(it) || price.matches(it) }?.let {
            return SafetyDecision.Confirm("Tap “${it.take(60)}”?")
        }
        if (labels.isEmpty() && confirmUnlabeled && !target.isPassword) {
            return SafetyDecision.Confirm("Tap an element without a label?")
        }
        return SafetyDecision.Allow
    }

    private fun words(vararg words: String) = Regex(
        words.joinToString("|", prefix = """(?<!\p{L})(?:""", postfix = """)(?!\p{L})""") {
            Regex.escape(it)
        },
        RegexOption.IGNORE_CASE,
    )
}
