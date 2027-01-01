package ru.gigapisar.model

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.BufferedInputStream
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

class ModelManager(
    context: Context,
) {
    private val context = context.applicationContext

    private val modelDirectory: File =
        context.getDir(ModelConfig.DIRECTORY_NAME, Context.MODE_PRIVATE)

    fun file(name: String): File = File(modelDirectory, name)

    val legacyModelFile: File
        get() = file(ModelConfig.LEGACY_MODEL_FILE_NAME)

    val legacyVocabFile: File
        get() = file(ModelConfig.LEGACY_VOCAB_FILE_NAME)

    @Volatile
    private var newInstalledCached = false

    /** GigaAM v4 is on the phone, whole. */
    fun isNewInstalled(): Boolean {
        if (newInstalledCached) return true
        val installed =
            try {
                file(ModelConfig.READY_FILE_NAME).exists() &&
                    ModelConfig.FILES.all { (name, size) -> file(name).length() == size }
            } catch (_: Throwable) {
                false
            }
        if (installed) newInstalledCached = true
        return installed
    }

    /** TinyASR is on the phone, whole. */
    fun isTinyInstalled(): Boolean =
        try {
            file(ModelConfig.TINY_READY_FILE_NAME).exists() &&
                ModelConfig.TINY_FILES.all { (name, size) -> file(name).length() == size }
        } catch (_: Throwable) {
            false
        }

    /** What a download cut short by the system left behind. */
    fun clearTinyLeftovers() {
        file("tiny.tar.gz.part").delete()
        ModelConfig.TINY_FILES.keys.forEach { file("$it.part").delete() }
    }

    /** Downloads TinyASR next to GigaAM, which is not touched. */
    suspend fun downloadTiny(onProgress: suspend (Int) -> Unit) {
        withContext(Dispatchers.IO) {
            modelDirectory.mkdirs()
            val archive = file("tiny.tar.gz.part")
            try {
                downloadFromMirrors(
                    urls = listOf(ModelConfig.TINY_ARCHIVE_URL),
                    destination = archive,
                    expectedSha256 = ModelConfig.TINY_ARCHIVE_SHA256,
                    onProgress = onProgress,
                )
                require(archive.length() == ModelConfig.TINY_ARCHIVE_SIZE) { "Неверный размер модели: ${archive.length()}" }
                unpack(archive, ModelConfig.TINY_FILES)
                install(ModelConfig.TINY_FILES, ModelConfig.TINY_READY_FILE_NAME)
            } finally {
                clearTinyLeftovers()
            }
        }
    }

    /** The v3 model of the versions before 0.2.18 is still here. */
    fun isLegacyInstalled(): Boolean =
        try {
            file(ModelConfig.LEGACY_READY_FILE_NAME).exists() &&
                legacyVocabFile.exists() &&
                legacyModelFile.length() == ModelConfig.LEGACY_MODEL_SIZE
        } catch (_: Throwable) {
            false
        }

    /** There is a model to dictate with, new or old. */
    fun isInstalled(): Boolean = isNewInstalled() || isLegacyInstalled()

    /**
     * Downloads GigaAM v4. The old model is left alone until the new one is whole, so
     * dictation works all the way through; then the old one is deleted.
     */
    suspend fun download(onProgress: suspend (Int) -> Unit) {
        withContext(Dispatchers.IO) {
            modelDirectory.mkdirs()
            newInstalledCached = false
            val ready = file(ModelConfig.READY_FILE_NAME)
            ready.delete()
            val archive = file("v4.tar.gz.part")
            try {
                downloadFromMirrors(
                    urls = listOf(ModelConfig.ARCHIVE_URL),
                    destination = archive,
                    expectedSha256 = ModelConfig.ARCHIVE_SHA256,
                    onProgress = onProgress,
                )
                require(archive.length() == ModelConfig.ARCHIVE_SIZE) {
                    "Неверный размер модели: ${archive.length()}"
                }
                unpack(archive, ModelConfig.FILES)
                archive.delete()
                ModelConfig.FILES.forEach { (name, size) ->
                    val part = file("$name.part")
                    require(part.length() == size) { "Неверный размер файла $name: ${part.length()}" }
                }
                installParts()
            } catch (error: Throwable) {
                ready.delete()
                archive.delete()
                ModelConfig.FILES.keys.forEach { name ->
                    file("$name.part").delete()
                    file(name).delete()
                }
                throw error
            }
        }
    }

    /**
     * The four "name.part" files are whole (downloaded, or copied from Valet): they become
     * the model, and the old one goes.
     */
    fun installParts() {
        install(ModelConfig.FILES, ModelConfig.READY_FILE_NAME)
        newInstalledCached = true
        file(ModelConfig.LEGACY_READY_FILE_NAME).delete()
        legacyModelFile.delete()
        legacyVocabFile.delete()
    }

    private fun install(
        files: Map<String, Long>,
        readyName: String,
    ) {
        files.forEach { (name, size) ->
            require(file("$name.part").length() == size) { "Неверный размер файла $name" }
        }
        file(readyName).delete()
        files.keys.forEach { name -> moveFile(file("$name.part"), file(name)) }
        file(readyName).writeText("ok")
    }

    /** A plain tar inside gzip: takes the files named in [files], skips the rest. */
    private suspend fun unpack(
        archive: File,
        files: Map<String, Long>,
    ) {
        java.util.zip.GZIPInputStream(BufferedInputStream(archive.inputStream(), 64 * 1024)).use { input ->
            val header = ByteArray(512)
            val buffer = ByteArray(64 * 1024)
            while (readFully(input, header)) {
                if (header.all { it == 0.toByte() }) break
                val name = String(header, 0, 100, Charsets.UTF_8).substringBefore('\u0000').substringAfterLast('/')
                val size = String(header, 124, 12, Charsets.US_ASCII).trim { it == ' ' || it == '\u0000' }.toLongOrNull(8) ?: 0L
                val regular = header[156] == '0'.code.toByte() || header[156] == 0.toByte()
                val output = if (regular && name in files) FileOutputStream(file("$name.part")) else null
                try {
                    var left = size
                    while (left > 0) {
                        currentCoroutineContext().ensureActive()
                        val count = input.read(buffer, 0, minOf(buffer.size.toLong(), left).toInt())
                        require(count > 0) { "Архив модели оборван" }
                        output?.write(buffer, 0, count)
                        left -= count
                    }
                } finally {
                    output?.close()
                }
                var padding = (512 - size % 512) % 512
                while (padding > 0) {
                    val skipped = input.read(buffer, 0, padding.toInt())
                    require(skipped > 0) { "Архив модели оборван" }
                    padding -= skipped
                }
            }
        }
    }

    private fun readFully(
        input: java.io.InputStream,
        into: ByteArray,
    ): Boolean {
        var done = 0
        while (done < into.size) {
            val count = input.read(into, done, into.size - done)
            if (count <= 0) return false
            done += count
        }
        return true
    }

    /** Tries each address in turn; the first (main) address's error is the one reported. */
    private suspend fun downloadFromMirrors(
        urls: List<String>,
        destination: File,
        expectedSha256: String?,
        onProgress: suspend (Int) -> Unit,
    ) {
        var lastError: Throwable? = null
        for (url in urls) {
            try {
                destination.delete()
                downloadFile(url = url, destination = destination, expectedSha256 = expectedSha256, onProgress = onProgress)
                return
            } catch (error: kotlinx.coroutines.CancellationException) {
                throw error
            } catch (error: Throwable) {
                if (lastError == null) lastError = error
            }
        }
        throw lastError ?: IllegalStateException("No download address")
    }

    private suspend fun downloadFile(
        url: String,
        destination: File,
        expectedSha256: String?,
        onProgress: suspend (Int) -> Unit,
    ) {
        val connection =
            URL(url).openConnection() as HttpURLConnection

        try {
            connection.connectTimeout = 20_000
            connection.readTimeout = 60_000
            connection.instanceFollowRedirects = true
            connection.requestMethod = "GET"

            connection.connect()

            val responseCode =
                connection.responseCode

            require(responseCode in 200..299) {
                "HTTP $responseCode при загрузке $url"
            }

            val totalBytes =
                connection.contentLengthLong

            val digest =
                MessageDigest.getInstance("SHA-256")

            BufferedInputStream(
                connection.inputStream,
                64 * 1024,
            ).use { input ->

                FileOutputStream(destination).use { output ->

                    val buffer =
                        ByteArray(64 * 1024)

                    var downloaded = 0L
                    var lastProgress = -1

                    while (true) {
                        currentCoroutineContext().ensureActive()

                        val count =
                            input.read(buffer)

                        if (count <= 0) {
                            break
                        }

                        output.write(
                            buffer,
                            0,
                            count,
                        )

                        digest.update(
                            buffer,
                            0,
                            count,
                        )

                        downloaded += count

                        if (totalBytes > 0) {
                            val progress =
                                (
                                    downloaded * 100L /
                                        totalBytes
                                ).toInt()
                                    .coerceIn(0, 100)

                            if (progress != lastProgress) {
                                lastProgress = progress
                                onProgress(progress)
                            }
                        }
                    }
                }
            }

            if (expectedSha256 != null) {
                val actualSha256 =
                    digest
                        .digest()
                        .joinToString("") {
                            "%02x".format(it)
                        }

                require(
                    actualSha256.equals(
                        expectedSha256,
                        ignoreCase = true,
                    ),
                ) {
                    "SHA-256 модели не совпадает. " +
                        "Ожидалось: $expectedSha256, " +
                        "получено: $actualSha256"
                }
            }
        } finally {
            connection.disconnect()
        }
    }

    private fun moveFile(
        source: File,
        destination: File,
    ) {
        require(source.exists()) {
            "Файл отсутствует: ${source.absolutePath}"
        }

        if (!source.renameTo(destination)) {
            source.copyTo(
                destination,
                overwrite = true,
            )

            source.delete()
        }
    }
}
