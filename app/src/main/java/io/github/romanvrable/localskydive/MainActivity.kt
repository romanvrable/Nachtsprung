package io.github.romanvrable.localskydive

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import io.github.romanvrable.localskydive.accessibility.PhoneAccessibilityService

class MainActivity : ComponentActivity() {
    private var microphoneGranted by mutableStateOf(false)
    private var accessibilityEnabled by mutableStateOf(false)

    private val requestMicrophone = registerForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        microphoneGranted = granted
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        refreshPermissions()
        setContent {
            MaterialTheme {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background,
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .verticalScroll(rememberScrollState())
                            .padding(24.dp),
                        verticalArrangement = Arrangement.spacedBy(16.dp),
                    ) {
                        Text("LocalSkydive", style = MaterialTheme.typography.headlineLarge)
                        Text(
                            "A phone assistant designed to work on-device. " +
                                "This preview does not send screen or microphone data to a server.",
                            style = MaterialTheme.typography.bodyLarge,
                        )

                        Card(modifier = Modifier.fillMaxWidth()) {
                            Column(
                                modifier = Modifier.padding(16.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Text("1. Privacy", style = MaterialTheme.typography.titleMedium)
                                Text(
                                    "Screen access is requested only through Android Accessibility. " +
                                        "Voice and vision models are not bundled yet; this preview " +
                                        "does not continuously record or automate the phone.",
                                )
                            }
                        }

                        Card(modifier = Modifier.fillMaxWidth()) {
                            Column(
                                modifier = Modifier.padding(16.dp),
                                verticalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                Text("2. Permissions", style = MaterialTheme.typography.titleMedium)
                                Text("Microphone: ${if (microphoneGranted) "granted" else "not granted"}")
                                Button(
                                    onClick = {
                                        requestMicrophone.launch(Manifest.permission.RECORD_AUDIO)
                                    },
                                    enabled = !microphoneGranted,
                                ) {
                                    Text(if (microphoneGranted) "Microphone ready" else "Allow microphone")
                                }
                                Text("Phone controls: ${if (accessibilityEnabled) "enabled" else "not enabled"}")
                                OutlinedButton(onClick = ::openAccessibilitySettings) {
                                    Text("Open Accessibility settings")
                                }
                            }
                        }

                        Card(modifier = Modifier.fillMaxWidth()) {
                            Column(
                                modifier = Modifier.padding(16.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Text("3. On-device models", style = MaterialTheme.typography.titleMedium)
                                Text("Vision: Sico-GUI-4B · speech: Fluid Speech Pro")
                                Text(
                                    "Model downloads, integrity checks, accelerator selection, and " +
                                        "inference are not wired up in this preview.",
                                    style = MaterialTheme.typography.bodyMedium,
                                )
                            }
                        }

                        Card(modifier = Modifier.fillMaxWidth()) {
                            Column(
                                modifier = Modifier.padding(16.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Text("4. Preview status", style = MaterialTheme.typography.titleMedium)
                                Text("Accessibility overlay: ${if (accessibilityEnabled) "ready" else "waiting for permission"}")
                                Text("Voice control: not available in this build")
                                Text("Vision actions: not available in this build")
                                Spacer(Modifier.height(4.dp))
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    OutlinedButton(onClick = ::openBatterySettings) {
                                        Text("Battery settings")
                                    }
                                    OutlinedButton(onClick = ::openProject) {
                                        Text("Project")
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        refreshPermissions()
    }

    private fun refreshPermissions() {
        microphoneGranted = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.RECORD_AUDIO,
        ) == PackageManager.PERMISSION_GRANTED
        accessibilityEnabled = PhoneAccessibilityService.isEnabled(this)
    }

    private fun openAccessibilitySettings() {
        startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
    }

    private fun openBatterySettings() {
        startActivity(
            Intent(
                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.parse("package:$packageName"),
            ),
        )
    }

    private fun openProject() {
        startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/romanvrable/LocalSkydive")))
    }
}
