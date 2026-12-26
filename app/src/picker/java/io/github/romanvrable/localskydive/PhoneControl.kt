package io.github.romanvrable.localskydive

/** The Picker edition has no Accessibility service and cannot operate the phone. */
internal object PhoneControl {
    const val available = false

    fun start(task: String) = false

    fun stop() = Unit
}
