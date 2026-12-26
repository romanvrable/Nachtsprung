package io.github.romanvrable.localskydive

import android.content.Context
import io.github.romanvrable.localskydive.accessibility.PhoneAccessibilityService

internal object PhoneControl {
    const val available = true

    fun isEnabled(context: Context): Boolean = PhoneAccessibilityService.isEnabled(context)

    fun start(task: String): Boolean = PhoneAccessibilityService.startTask(task)

    fun stop() = PhoneAccessibilityService.stopTask()
}
