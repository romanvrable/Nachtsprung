package io.github.romanvrable.localskydive.vision

import java.util.concurrent.atomic.AtomicLong
internal object SicoVisionEngine {
    private val sessions = VisionSessionCoordinator()
    private val requests = AtomicLong()
    @Volatile private var libraryLoaded = false

    fun nextRequestId(): Long = requests.incrementAndGet()

    suspend fun analyze(
        requestId: Long,
        modelPath: String,
        projectorPath: String,
        backendDirectory: String,
        image: ByteArray,
        task: String,
        accessibilityLabels: String,
        onModelLoaded: suspend () -> Unit,
    ): String = sessions.run(
        begin = {
            if (!libraryLoaded) {
                System.loadLibrary("localskydive_inference")
                libraryLoaded = true
            }
            nativeBegin(requestId)
        },
        load = { nativeLoad(modelPath, projectorPath, backendDirectory) },
        infer = { nativeAnalyze(image, task, accessibilityLabels) },
        release = ::nativeUnload,
        onModelLoaded = onModelLoaded,
    )

    fun cancel(requestId: Long) {
        if (libraryLoaded) nativeCancel(requestId)
    }

    private external fun nativeBegin(requestId: Long)
    private external fun nativeCancel(requestId: Long)

    private external fun nativeLoad(
        modelPath: String,
        projectorPath: String,
        backendDirectory: String,
    )

    private external fun nativeAnalyze(
        image: ByteArray,
        task: String,
        accessibilityLabels: String,
    ): String

    private external fun nativeUnload()
}
