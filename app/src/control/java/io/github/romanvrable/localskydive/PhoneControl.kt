package io.github.romanvrable.localskydive

import io.github.romanvrable.localskydive.accessibility.PhoneAccessibilityService

internal object PhoneControl {
    const val available = true

    fun start(task: String): Boolean = PhoneAccessibilityService.startTask(task)

    fun stop() = PhoneAccessibilityService.stopTask()
}
