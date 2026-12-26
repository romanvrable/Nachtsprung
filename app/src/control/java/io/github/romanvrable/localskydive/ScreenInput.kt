package io.github.romanvrable.localskydive

import android.content.Intent
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import io.github.romanvrable.localskydive.accessibility.PhoneAccessibilityService
import io.github.romanvrable.localskydive.agent.ScreenObservationRepository

internal class ScreenInput(private val activity: ComponentActivity) : DefaultLifecycleObserver {
    var enabled by mutableStateOf(false)
        private set

    init {
        activity.lifecycle.addObserver(this)
    }

    override fun onResume(owner: LifecycleOwner) {
        enabled = PhoneControl.isEnabled(activity)
        // Coming back without capturing withdraws the offer.
        PhoneAccessibilityService.withdrawCapture()
    }

    fun openAccessibilitySettings() {
        activity.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
    }

    /** Steps aside and shows a capture button over whatever the user wants to ask about. */
    fun request() {
        if (PhoneAccessibilityService.offerCapture()) {
            activity.moveTaskToBack(true)
            return
        }
        val id = ScreenObservationRepository.beginCapture() ?: return
        ScreenObservationRepository.completeCapture(
            id,
            Result.failure(IllegalStateException(activity.getString(R.string.screen_capture_unavailable))),
        )
    }
}
