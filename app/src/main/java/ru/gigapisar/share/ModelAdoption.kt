package ru.gigapisar.share

import android.content.Context
import android.net.Uri
import ru.gigapisar.model.ModelConfig
import ru.gigapisar.model.ModelManager
import java.io.File

/**
 * Vahter was installed first and already holds GigaAM v4: Pisar copies the files from it on
 * the phone instead of downloading 172 MB again. The donor must be a trusted app ([Trust]);
 * every file must have its exact size, like after a download.
 */
object ModelAdoption {
    /** Vahter and its debug build. */
    private val DONORS = listOf("app.vahter.assistant", "app.vahter.assistant.dev")

    /** The authority of a trusted app that has the whole model, or null. */
    fun donor(context: Context): String? {
        for (name in DONORS) {
            val authority = "$name.model"
            try {
                val provider = context.packageManager.resolveContentProvider(authority, 0) ?: continue
                if (provider.packageName != name || !Trust.packageTrusted(context, name)) continue
                val status = context.contentResolver.call(Uri.parse("content://$authority"), "status", null, null)
                if (status?.getBoolean("ready") == true) return authority
            } catch (_: Exception) {
                // No such app, or it is not answering: the model is downloaded as usual.
            }
        }
        return null
    }

    /** Copies the model from [authority]; reports 0..100. Throws if a file is missing or cut short. */
    fun adopt(
        context: Context,
        manager: ModelManager,
        authority: String,
        onProgress: (Int) -> Unit,
    ) {
        val total = ModelConfig.FILES.values.sum()
        var done = 0L
        var last = -1
        val parts = mutableListOf<File>()
        try {
            manager.file(ModelConfig.READY_FILE_NAME).parentFile?.mkdirs()
            for ((name, size) in ModelConfig.FILES) {
                val part = manager.file("$name.part").also { parts += it }
                val input =
                    context.contentResolver.openInputStream(Uri.parse("content://$authority/$name"))
                        ?: error("No $name")
                input.use { source ->
                    part.outputStream().use { target ->
                        val buffer = ByteArray(256 * 1024)
                        while (true) {
                            val n = source.read(buffer)
                            if (n < 0) break
                            target.write(buffer, 0, n)
                            done += n
                            val percent = (100 * done / total).toInt().coerceIn(0, 100)
                            if (percent != last) {
                                last = percent
                                onProgress(percent)
                            }
                        }
                    }
                }
                require(part.length() == size) { "Wrong size of $name: ${part.length()}" }
            }
            manager.installParts()
        } catch (error: Throwable) {
            parts.forEach { it.delete() }
            throw error
        }
    }
}
