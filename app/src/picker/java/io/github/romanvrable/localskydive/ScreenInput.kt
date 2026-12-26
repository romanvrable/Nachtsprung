package io.github.romanvrable.localskydive

import android.content.ActivityNotFoundException
import android.content.ContentResolver
import android.graphics.ImageDecoder
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.lifecycleScope
import io.github.romanvrable.localskydive.agent.ScreenObservation
import io.github.romanvrable.localskydive.agent.ScreenObservationRepository
import io.github.romanvrable.localskydive.agent.screenshotSize
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal class ScreenInput(private val activity: ComponentActivity) {
    val enabled = true

    private val picker = activity.registerForActivityResult(PickVisualMedia()) { uri ->
        if (uri == null) return@registerForActivityResult
        activity.lifecycleScope.launch {
            val id = ScreenObservationRepository.beginCapture() ?: return@launch
            try {
                val image = withContext(Dispatchers.IO) { decode(uri) }
                ScreenObservationRepository.completeCapture(id, Result.success(image))
            } catch (cancelled: CancellationException) {
                ScreenObservationRepository.cancelCapture(id)
                throw cancelled
            } catch (_: Exception) {
                reportFailure(id, R.string.picker_decode_error)
            }
        }
    }

    @Composable
    fun Permissions() {
        Text(stringResource(R.string.picker_privacy))
    }

    fun request() {
        try {
            picker.launch(PickVisualMediaRequest(PickVisualMedia.ImageOnly))
        } catch (_: ActivityNotFoundException) {
            val id = ScreenObservationRepository.beginCapture() ?: return
            reportFailure(id, R.string.picker_unavailable)
        }
    }

    private fun reportFailure(id: Long, message: Int) {
        ScreenObservationRepository.completeCapture(
            id,
            Result.failure(IllegalStateException(activity.getString(message))),
        )
    }

    private fun decode(uri: Uri): ScreenObservation {
        require(uri.scheme == ContentResolver.SCHEME_CONTENT)
        val source = ImageDecoder.createSource(activity.contentResolver, uri)
        val bitmap = ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
            require(!info.isAnimated)
            val (width, height) = screenshotSize(info.size.width, info.size.height)
            decoder.setTargetSize(width, height)
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        }
        return ScreenObservation(
            packageName = null,
            displayWidth = bitmap.width,
            displayHeight = bitmap.height,
            screenshot = bitmap,
            elements = emptyList(),
        )
    }
}
