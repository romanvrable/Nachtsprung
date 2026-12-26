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

/** Where setup opens. Updates from an install that already works skip it. */
internal fun firstSetupStep(saved: String?, working: Boolean): SetupStep =
    SetupStep.entries.firstOrNull { it.name == saved }
        ?: if (working) SetupStep.DONE else SetupStep.WELCOME

/** Setup progress, kept across restarts. */
internal class SetupProgress(context: Context, working: Boolean) {
    private val preferences = context.getSharedPreferences("setup", Context.MODE_PRIVATE)
    private var current by mutableStateOf(
        firstSetupStep(preferences.getString("step", null), working),
    )
    private var tried by mutableStateOf(preferences.getBoolean("tried_accessibility", false))

    /** Set when the home screen sent the user here only to switch phone control back on. */
    var repairing = false

    var step: SetupStep
        get() = current
        set(value) {
            current = value
            preferences.edit().putString("step", value.name).apply()
        }

    /** Whether the Accessibility switch was already tried, so restricted-settings help applies. */
    var triedAccessibility: Boolean
        get() = tried
        set(value) {
            tried = value
            preferences.edit().putBoolean("tried_accessibility", value).apply()
        }
}
