package io.github.romanvrable.localskydive.assistant

import android.app.StatusBarManager
import android.app.role.RoleManager
import android.content.ComponentName
import android.content.Intent
import android.graphics.drawable.Icon
import android.os.Build
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import io.github.romanvrable.localskydive.R

/** The default-assistant role and the Quick Settings tile: the two ways in from any app. */
internal class AssistantSetup(private val activity: ComponentActivity) : DefaultLifecycleObserver {
    var available by mutableStateOf(false)
        private set
    var selected by mutableStateOf(false)
        private set

    private val request = activity.registerForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) { refresh() }

    init {
        activity.lifecycle.addObserver(this)
    }

    override fun onResume(owner: LifecycleOwner) = refresh()

    private fun refresh() {
        val roles = activity.getSystemService(RoleManager::class.java)
        available = roles?.isRoleAvailable(RoleManager.ROLE_ASSISTANT) == true
        selected = available && roles?.isRoleHeld(RoleManager.ROLE_ASSISTANT) == true
    }

    /** Some phones refuse the role dialog for assistants, so the settings screen is offered too. */
    fun select() {
        val roles = activity.getSystemService(RoleManager::class.java) ?: return
        if (roles.isRoleAvailable(RoleManager.ROLE_ASSISTANT)) {
            request.launch(roles.createRequestRoleIntent(RoleManager.ROLE_ASSISTANT))
        }
    }

    fun openDefaultApps() {
        activity.startActivity(Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS))
    }

    val canAddTile = Build.VERSION.SDK_INT >= 33

    fun addTile() {
        if (Build.VERSION.SDK_INT < 33) return
        activity.getSystemService(StatusBarManager::class.java).requestAddTileService(
            ComponentName(activity, AssistantTileService::class.java),
            activity.getString(R.string.app_name),
            Icon.createWithResource(activity, R.drawable.ic_assistant),
            activity.mainExecutor,
        ) {}
    }
}
