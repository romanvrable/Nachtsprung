package io.github.romanvrable.localskydive.ui

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

internal enum class SetupStep { WELCOME, PHONE_CONTROL, DOWNLOAD, EXTRAS, FIRST_TASK, DONE }

/** The step after [step]; the Picker edition has no phone control to turn on. */
internal fun nextSetupStep(step: SetupStep, controlEdition: Boolean): SetupStep {
    val next = SetupStep.entries.getOrElse(step.ordinal + 1) { SetupStep.DONE }
    return if (next == SetupStep.PHONE_CONTROL && !controlEdition) SetupStep.DOWNLOAD else next
}

/** Where Back goes from [step], or null to leave the app. A repair goes back home. */
internal fun previousSetupStep(
    step: SetupStep,
    controlEdition: Boolean,
    controlEnabled: Boolean,
    repairing: Boolean,
): SetupStep? {
    if (repairing) return SetupStep.DONE
    // Going back to phone control that is already on would only jump forward again.
    return SetupStep.entries.take(step.ordinal)
        .lastOrNull { it != SetupStep.PHONE_CONTROL || controlEdition && !controlEnabled }
}

/** Where setup opens. Updates from an install that already works skip it. */
internal fun firstSetupStep(saved: String?, working: Boolean): SetupStep =
    SetupStep.entries.firstOrNull { it.name == saved }
        ?: if (working) SetupStep.DONE else SetupStep.WELCOME

/** Setup progress, kept across restarts. */
internal class SetupProgress(context: Context, working: Boolean) {
    private val preferences = context.getSharedPreferences("setup", Context.MODE_PRIVATE)
    private var current by mutableStateOf(
        firstSetupStep(preferences.getString("step", null), working).also {
            if (it == SetupStep.DONE) save(it)
        },
    )
    private var tried by mutableStateOf(preferences.getBoolean("tried_accessibility", false))

    /** Set when the home screen sent the user here only to switch phone control back on. */
    var repairing = false

    var step: SetupStep
        get() = current
        set(value) {
            current = value
            // A repair abandoned halfway should reopen on the home screen, not in setup.
            if (!repairing) save(value)
        }

    private fun save(step: SetupStep) = preferences.edit().putString("step", step.name).apply()

    /** Whether the Accessibility switch was already tried, so restricted-settings help applies. */
    var triedAccessibility: Boolean
        get() = tried
        set(value) {
            tried = value
            preferences.edit().putBoolean("tried_accessibility", value).apply()
        }
}
