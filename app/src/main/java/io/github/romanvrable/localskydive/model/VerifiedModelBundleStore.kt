package io.github.romanvrable.localskydive.model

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
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal data class PinnedModelArtifact(
    val name: String,
    val sizeBytes: Long,
    val sha256: String,
    val url: URL,
)

internal data class ModelDownloadProgress(
    val fileName: String,
    val downloadedBytes: Long,
    val totalBytes: Long,
)

internal class InsufficientStorageException(val shortfallBytes: Long) :
    IOException("Not enough storage: $shortfallBytes more bytes are needed")

/** How many bytes must be freed before a download fits, keeping a little room spare. */
internal fun storageShortfall(missingBytes: Long, allocatableBytes: Long): Long =
    (missingBytes + 100L * 1024 * 1024 - allocatableBytes).coerceAtLeast(0)

internal object ModelBundleDownloadLocks {
    private val locks = ConcurrentHashMap<String, Mutex>()

    fun forDirectory(directory: File): Mutex =
        locks.computeIfAbsent(directory.absolutePath) { Mutex() }
}

internal suspend fun <T> withModelBundleDownloadLock(
    directory: File,
    block: suspend () -> T,
): T = ModelBundleDownloadLocks.forDirectory(directory).withLock { block() }

internal fun isTrustedModelDownloadUrl(url: URL, trustedDomains: Set<String>): Boolean {
    if (url.protocol != "https" || (url.port != -1 && url.port != 443)) return false
    val host = url.host.lowercase(Locale.ROOT)
    return trustedDomains.any { domain ->
        host == domain || host.endsWith(".$domain")
    }
}

internal class VerifiedModelBundleStore(
    context: Context,
    directoryName: String,
    private val revision: String,
    private val artifacts: List<PinnedModelArtifact>,
    private val trustedDomains: Set<String>,
) {
    private val modelDirectory = File(context.filesDir, "models/$directoryName")
    private val installMarker = File(modelDirectory, ".installed")
    private val totalBytes = artifacts.sumOf(PinnedModelArtifact::sizeBytes)
    private val storageManager = context.applicationContext.getSystemService(StorageManager::class.java)

    init {
        require(artifacts.isNotEmpty())
        require(artifacts.map(PinnedModelArtifact::name).distinct().size == artifacts.size)
        require(artifacts.all {
            it.name.isNotBlank() && '/' !in it.name && '\\' !in it.name &&
                it.name != "." && it.name != ".." &&
                it.sizeBytes > 0 && it.sha256.matches(Regex("^[a-f0-9]{64}$"))
        })
        require(trustedDomains.isNotEmpty())
    }

    fun isInstalled(): Boolean =
        installMarker.isFile &&
            installMarker.readText() == revision &&
            artifacts.all { File(modelDirectory, it.name).length() == it.sizeBytes }

    fun path(name: String): String {
        require(artifacts.any { it.name == name }) { "Unknown model file: $name" }
        return File(modelDirectory, name).absolutePath
    }

    suspend fun download(
        onProgress: suspend (ModelDownloadProgress) -> Unit,
    ) = withModelBundleDownloadLock(modelDirectory) {
        withContext(Dispatchers.IO) {
            downloadModelBundle(onProgress)
        }
    }

    private suspend fun downloadModelBundle(
        onProgress: suspend (ModelDownloadProgress) -> Unit,
    ) {
        if (!modelDirectory.isDirectory && !modelDirectory.mkdirs()) {
            throw IOException("Could not create the model directory")
        }
        installMarker.delete()

        var completedBytes = 0L
        val validFiles = mutableSetOf<String>()
        for (artifact in artifacts) {
            currentCoroutineContext().ensureActive()
            val file = File(modelDirectory, artifact.name)
            if (file.isFile &&
                file.length() == artifact.sizeBytes &&
                sha256(file) == artifact.sha256
            ) {
                validFiles += artifact.name
                completedBytes += artifact.sizeBytes
            } else if (file.exists() && !file.delete()) {
                throw IOException("Could not replace the invalid model file ${artifact.name}")
            }
        }

        var partialBytes = 0L
        for (artifact in artifacts.filterNot { it.name in validFiles }) {
            val partial = File(modelDirectory, "${artifact.name}.part")
            val partialSize = partial.length()
            if (partialSize == artifact.sizeBytes && sha256(partial) == artifact.sha256) {
                Files.move(
                    partial.toPath(),
                    File(modelDirectory, artifact.name).toPath(),
                    StandardCopyOption.REPLACE_EXISTING,
                )
                validFiles += artifact.name
                completedBytes += artifact.sizeBytes
            } else if (partialSize >= artifact.sizeBytes && !partial.delete()) {
                throw IOException("Could not remove incomplete model file ${artifact.name}")
            } else {
                partialBytes += partial.length()
            }
        }

        val missingBytes = totalBytes - completedBytes - partialBytes
        val allocatableBytes = storageManager.getAllocatableBytes(
            StorageManager.UUID_DEFAULT,
        )
        val shortfall = storageShortfall(missingBytes, allocatableBytes)
        if (shortfall > 0) throw InsufficientStorageException(shortfall)

        onProgress(ModelDownloadProgress("", completedBytes + partialBytes, totalBytes))
        for (artifact in artifacts) {
            currentCoroutineContext().ensureActive()
            if (artifact.name in validFiles) continue

            val destination = File(modelDirectory, artifact.name)
            val partial = File(modelDirectory, "${artifact.name}.part")
            val existingPartialBytes = partial.length()
            val progressBase = completedBytes + partialBytes - existingPartialBytes
            downloadFile(artifact, partial) { currentFileBytes ->
                onProgress(
                    ModelDownloadProgress(
                        artifact.name,
                        progressBase + currentFileBytes,
                        totalBytes,
                    ),
                )
            }
            currentCoroutineContext().ensureActive()
            if (partial.length() != artifact.sizeBytes || sha256(partial) != artifact.sha256) {
                partial.delete()
                throw IOException("Integrity check failed for ${artifact.name}; retry the download")
            }
            Files.move(
                partial.toPath(),
                destination.toPath(),
                StandardCopyOption.REPLACE_EXISTING,
            )
            completedBytes += artifact.sizeBytes
            partialBytes -= existingPartialBytes
            onProgress(
                ModelDownloadProgress(
                    artifact.name,
                    completedBytes + partialBytes,
                    totalBytes,
                ),
            )
        }

        installMarker.writeText(revision)
    }

    private suspend fun downloadFile(
        artifact: PinnedModelArtifact,
        partial: File,
        onFileProgress: suspend (Long) -> Unit,
    ) {
        var offset = partial.length().coerceAtMost(artifact.sizeBytes)
        if (offset >= artifact.sizeBytes) {
            partial.delete()
            offset = 0
        }
        val connection = openResponse(artifact.url, offset)
        try {
            if (connection.responseCode == HttpURLConnection.HTTP_OK) {
                offset = 0
            } else if (connection.responseCode == HttpURLConnection.HTTP_PARTIAL) {
                val range = parseContentRange(connection.getHeaderField("Content-Range"))
                if (range.first != offset || range.second != artifact.sizeBytes) {
                    throw IOException("Server returned an invalid range for ${artifact.name}")
                }
            } else {
                throw IOException(
                    "Model download failed for ${artifact.name}: HTTP ${connection.responseCode}",
                )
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
                        if (downloaded > artifact.sizeBytes) {
                            throw IOException("Downloaded data exceeds expected size for ${artifact.name}")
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
            if (downloaded != artifact.sizeBytes) {
                throw IOException("Download incomplete for ${artifact.name}; retry to resume")
            }
        } finally {
            connection.disconnect()
        }
    }

    private suspend fun openResponse(url: URL, offset: Long): HttpURLConnection {
        var current = url
        repeat(6) {
            currentCoroutineContext().ensureActive()
            if (!isTrustedDownloadUrl(current)) {
                throw IOException("Refusing model download redirect to an untrusted host")
            }
            val connection = current.openConnection() as HttpURLConnection
            connection.instanceFollowRedirects = false
            connection.connectTimeout = 20_000
            connection.readTimeout = 60_000
            connection.setRequestProperty("User-Agent", "Nachtsprung/0.1")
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
        throw IOException("Too many redirects while downloading the model")
    }

    private fun isTrustedDownloadUrl(url: URL): Boolean {
        return isTrustedModelDownloadUrl(url, trustedDomains)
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
