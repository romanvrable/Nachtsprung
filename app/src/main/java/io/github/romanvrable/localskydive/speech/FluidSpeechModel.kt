package io.github.romanvrable.localskydive.speech

import android.content.Context
import android.os.storage.StorageManager
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

internal data class ModelFileSpec(
    val name: String,
    val sizeBytes: Long,
    val sha256: String,
)

internal object FluidSpeechModel {
    const val revision = "fa588e9f87f1b9ad0ca2e2d8f7eaf84dc3803581"
    const val modelType = "nemo_transducer"
    const val sampleRate = 16_000

    private const val repository = "FluidVoice-Labs/fluid-speech-pro-onnx"

    val files = listOf(
        ModelFileSpec(
            "encoder-model.int8.onnx",
            955_592,
            "07ad77459bd3bb165c2c53e978ed1dfd64c6e129b18af2ec5ee38343be1d4451",
        ),
        ModelFileSpec(
            "encoder-model.int8.onnx.data",
            745_971_712,
            "d2f8bfbb1fa399f207cde85aa3fabee0d67f6730cb31cbf31832c10de69f9c3c",
        ),
        ModelFileSpec(
            "decoder.int8.onnx",
            4_797,
            "0bd3e225124a8a90373e500f62516270fd85fdf42237aa569489b232d21cac08",
        ),
        ModelFileSpec(
            "decoder.int8.onnx.data",
            47_251_456,
            "632c3cbf59d3e52d2f7f4dda3bf8e28c045f7a3bb3dbef0f44529ba63926efaa",
        ),
        ModelFileSpec(
            "joiner.int8.onnx",
            2_754,
            "c0e995b659ed5e15fc0c38408ee56cd9a03e6d3329f304c32b9d5017c8cdd381",
        ),
        ModelFileSpec(
            "joiner.int8.onnx.data",
            6_564_352,
            "7473427ab99417fae8cf7025ba11507cb5dcc223194bae2f79064dde0936d0af",
        ),
        ModelFileSpec(
            "vocab.txt",
            93_939,
            "d58544679ea4bc6ac563d1f545eb7d474bd6cfa467f0a6e2c1dc1c7d37e3c35d",
        ),
        ModelFileSpec(
            "LICENSE",
            18_657,
            "9ba9550ad48438d0836ddab3da480b3b69ffa0aac7b7878b5a0039e7ab429411",
        ),
        ModelFileSpec(
            "NOTICE",
            451,
            "fb46bca8b337792a755ec6c77e0e33ebd27d181f46540e4b88382d179942625c",
        ),
    )

    val totalBytes: Long = files.sumOf(ModelFileSpec::sizeBytes)

    fun urlFor(file: ModelFileSpec): URL =
        URL("https://huggingface.co/$repository/resolve/$revision/${file.name}")

    fun isTrustedDownloadUrl(url: URL): Boolean {
        if (url.protocol != "https" || (url.port != -1 && url.port != 443)) return false
        val host = url.host.lowercase(Locale.ROOT)
        return host == "huggingface.co" ||
            host.endsWith(".huggingface.co") ||
            host == "hf.co" ||
            host.endsWith(".hf.co")
    }
}

internal data class ModelDownloadProgress(
    val fileName: String,
    val downloadedBytes: Long,
    val totalBytes: Long,
)

internal class FluidSpeechModelStore(private val context: Context) {
    private val modelDirectory = File(context.filesDir, "models/fluid-speech-pro-int8")
    private val installMarker = File(modelDirectory, ".installed")

    fun isInstalled(): Boolean =
        installMarker.isFile &&
            installMarker.readText() == FluidSpeechModel.revision &&
            FluidSpeechModel.files.all { File(modelDirectory, it.name).length() == it.sizeBytes }

    fun modelPath(name: String): String {
        require(FluidSpeechModel.files.any { it.name == name }) { "Unknown model file: $name" }
        return File(modelDirectory, name).absolutePath
    }

    suspend fun download(
        onProgress: suspend (ModelDownloadProgress) -> Unit,
    ) = withContext(Dispatchers.IO) {
        if (!modelDirectory.isDirectory && !modelDirectory.mkdirs()) {
            throw IOException("Could not create the speech model directory")
        }
        installMarker.delete()

        var completedBytes = 0L
        val validFiles = mutableSetOf<String>()
        for (spec in FluidSpeechModel.files) {
            currentCoroutineContext().ensureActive()
            val file = File(modelDirectory, spec.name)
            if (file.isFile && file.length() == spec.sizeBytes && sha256(file) == spec.sha256) {
                validFiles += spec.name
                completedBytes += spec.sizeBytes
            } else if (file.exists() && !file.delete()) {
                throw IOException("Could not replace the invalid model file ${spec.name}")
            }
        }

        var partialBytes = 0L
        for (spec in FluidSpeechModel.files.filterNot { it.name in validFiles }) {
            val partial = File(modelDirectory, "${spec.name}.part")
            val partialSize = partial.length()
            if (partialSize == spec.sizeBytes && sha256(partial) == spec.sha256) {
                Files.move(
                    partial.toPath(),
                    File(modelDirectory, spec.name).toPath(),
                    StandardCopyOption.REPLACE_EXISTING,
                )
                validFiles += spec.name
                completedBytes += spec.sizeBytes
            } else if (partialSize >= spec.sizeBytes && !partial.delete()) {
                throw IOException("Could not remove incomplete model file ${spec.name}")
            } else {
                partialBytes += partial.length()
            }
        }
        val missingBytes = FluidSpeechModel.totalBytes - completedBytes - partialBytes
        val reserveBytes = 100L * 1024 * 1024
        val allocatableBytes = context.getSystemService(StorageManager::class.java)
            .getAllocatableBytes(StorageManager.UUID_DEFAULT)
        if (allocatableBytes < missingBytes + reserveBytes) {
            throw IOException("Free at least 100 MB more storage, then retry the model download")
        }

        onProgress(ModelDownloadProgress("", completedBytes + partialBytes, FluidSpeechModel.totalBytes))
        for (spec in FluidSpeechModel.files) {
            currentCoroutineContext().ensureActive()
            if (spec.name in validFiles) continue

            val destination = File(modelDirectory, spec.name)
            val partial = File(modelDirectory, "${spec.name}.part")
            val existingPartialBytes = partial.length()
            val progressBase = completedBytes + partialBytes - existingPartialBytes
            downloadFile(spec, partial) { currentFileBytes ->
                onProgress(
                    ModelDownloadProgress(
                        spec.name,
                        progressBase + currentFileBytes,
                        FluidSpeechModel.totalBytes,
                    ),
                )
            }
            currentCoroutineContext().ensureActive()
            if (partial.length() != spec.sizeBytes || sha256(partial) != spec.sha256) {
                partial.delete()
                throw IOException("Integrity check failed for ${spec.name}; retry the download")
            }
            Files.move(
                partial.toPath(),
                destination.toPath(),
                StandardCopyOption.REPLACE_EXISTING,
            )
            completedBytes += spec.sizeBytes
            partialBytes -= existingPartialBytes
            onProgress(
                ModelDownloadProgress(
                    spec.name,
                    completedBytes + partialBytes,
                    FluidSpeechModel.totalBytes,
                ),
            )
        }

        installMarker.writeText(FluidSpeechModel.revision)
    }

    private suspend fun downloadFile(
        spec: ModelFileSpec,
        partial: File,
        onFileProgress: suspend (Long) -> Unit,
    ) {
        var offset = partial.length().coerceAtMost(spec.sizeBytes)
        if (offset >= spec.sizeBytes) {
            partial.delete()
            offset = 0
        }
        var connection = openResponse(FluidSpeechModel.urlFor(spec), offset)
        try {
            if (connection.responseCode == HttpURLConnection.HTTP_OK) {
                offset = 0
            } else if (connection.responseCode == HttpURLConnection.HTTP_PARTIAL) {
                val range = parseContentRange(connection.getHeaderField("Content-Range"))
                if (range.first != offset || range.second != spec.sizeBytes) {
                    throw IOException("Server returned an invalid range for ${spec.name}")
                }
            } else {
                throw IOException("Model download failed for ${spec.name}: HTTP ${connection.responseCode}")
            }

            var downloaded = offset
            var lastReportedBytes = -1L
            var lastReportedAt = System.nanoTime()
            FileOutputStream(partial, offset > 0).use { output ->
                connection.inputStream.use { input ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val count = input.read(buffer)
                        if (count < 0) break
                        downloaded += count
                        if (downloaded > spec.sizeBytes) {
                            throw IOException("Downloaded data exceeds expected size for ${spec.name}")
                        }
                        output.write(buffer, 0, count)
                        val now = System.nanoTime()
                        if (downloaded - lastReportedBytes >= 1024 * 1024 ||
                            now - lastReportedAt >= 500_000_000L
                        ) {
                            onFileProgress(downloaded)
                            lastReportedBytes = downloaded
                            lastReportedAt = now
                        }
                    }
                }
                output.fd.sync()
            }
            if (downloaded != spec.sizeBytes) {
                throw IOException("Download incomplete for ${spec.name}; retry to resume")
            }
        } finally {
            connection.disconnect()
        }
    }

    private suspend fun openResponse(url: URL, offset: Long): HttpURLConnection {
        var current = url
        repeat(6) {
            currentCoroutineContext().ensureActive()
            if (!FluidSpeechModel.isTrustedDownloadUrl(current)) {
                throw IOException("Refusing model download redirect to an untrusted host")
            }
            val connection = current.openConnection() as HttpURLConnection
            connection.instanceFollowRedirects = false
            connection.connectTimeout = 20_000
            connection.readTimeout = 60_000
            connection.setRequestProperty("User-Agent", "LocalSkydive/0.1")
            connection.setRequestProperty("Accept", "application/octet-stream")
            if (offset > 0) connection.setRequestProperty("Range", "bytes=$offset-")

            val status = connection.responseCode
            if (status in 300..399) {
                val location = connection.getHeaderField("Location")
                    ?: throw IOException("Model download redirect did not include a destination")
                connection.disconnect()
                current = URL(current, location)
            } else {
                return connection
            }
        }
        throw IOException("Too many redirects while downloading the speech model")
    }

    private fun parseContentRange(header: String?): Pair<Long, Long> {
        val match = Regex("^bytes (\\d+)-\\d+/(\\d+)$").matchEntire(header.orEmpty())
            ?: throw IOException("Model download returned an invalid Content-Range")
        return match.groupValues[1].toLong() to match.groupValues[2].toLong()
    }

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().buffered().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
}
