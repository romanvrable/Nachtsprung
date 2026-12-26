package io.github.romanvrable.localskydive

import android.content.Context

/** The Picker edition has no Accessibility service and cannot operate the phone. */
internal object PhoneControl {
    const val available = false

    fun isEnabled(context: Context) = false

    fun start(task: String) = false

    fun stop() = Unit
}
