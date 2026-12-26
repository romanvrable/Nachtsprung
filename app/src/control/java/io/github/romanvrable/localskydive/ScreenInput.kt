package io.github.romanvrable.localskydive

import android.content.Intent
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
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
        enabled = PhoneAccessibilityService.isEnabled(activity)
    }

    @Composable
    fun Permissions() {
        Text(stringResource(if (enabled) R.string.accessibility_enabled else R.string.accessibility_disabled))
        OutlinedButton(onClick = { activity.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }) {
            Text(stringResource(R.string.accessibility_settings))
        }
    }

    fun request() {
        val id = ScreenObservationRepository.beginCapture() ?: return
        val requested = PhoneAccessibilityService.captureScreen {
            ScreenObservationRepository.completeCapture(id, it)
        }
        if (!requested) {
            ScreenObservationRepository.completeCapture(
                id,
                Result.failure(IllegalStateException(activity.getString(R.string.screen_capture_unavailable))),
            )
        }
    }
}
