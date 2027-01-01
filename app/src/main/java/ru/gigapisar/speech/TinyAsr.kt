package ru.gigapisar.speech

import android.content.Context
import android.os.Build
import org.json.JSONArray
import ru.gigapisar.audio.AudioRecorder
import ru.gigapisar.model.ModelConfig
import ru.gigapisar.model.ModelManager
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.Future

/**
 * TinyASR by Telegram, the small model that listens while the person speaks. Its files are
 * downloaded when it is picked ([ModelManager.downloadTiny]). Everything native runs on one thread.
 */
class TinyAsr(
    context: Context,
) {
    private val manager = ModelManager(context)
    private val worker = Executors.newSingleThreadExecutor { Thread(it, "TinyAsr") }

    // Worker thread only.
    private var models = 0L
    private var open: Take? = null

    private fun loaded(): Long {
        if (models == 0L) {
            loadLibrary
            models =
                nativeLoad(
                    bytes(ModelConfig.TINY_MODEL_FILE_NAME),
                    bytes(ModelConfig.TINY_VAD_FILE_NAME),
                    (Runtime.getRuntime().availableProcessors() / 2).coerceIn(1, 4),
                )
            check(models != 0L) { "TinyASR model did not load" }
        }
        return models
    }

    private fun bytes(name: String): ByteArray = manager.file(name).readBytes()

    /** Loads the model ahead of the first take. */
    fun prepare() {
        later { runCatching { loaded() } }
    }

    /** Frees the memory; the next take loads the model again. */
    fun close() {
        later {
            open?.end()
            if (models != 0L) nativeFree(models)
            models = 0L
        }
    }

    /** The service stops: frees the memory and the thread. */
    fun shutdown() {
        close()
        worker.shutdown()
    }

    /** After [shutdown] there is nothing left to do the work, and nothing to do it for. */
    private fun later(work: () -> Unit) {
        try {
            worker.execute(work)
        } catch (_: java.util.concurrent.RejectedExecutionException) {
        }
    }

    /** A take begins; one left open before it is thrown away. */
    fun begin(onText: (settled: String, tentative: String) -> Unit): Take = Take(onText)

    /** One recording: fed from the recorder's thread, recognized on the worker's. */
    inner class Take(
        private val onText: (String, String) -> Unit,
    ) {
        // Worker thread only.
        private var session = 0L
        private val settled = StringBuilder()
        private var tentative = ""
        private var shown = ""
        private var failure: Throwable? = null

        init {
            later {
                try {
                    open?.end()
                    session = nativeSession(loaded())
                    check(session != 0L) { "TinyASR did not start" }
                    open = this
                    // A take that starts mid-word loses that word without a little silence before it.
                    push(FloatArray(AudioRecorder.SAMPLE_RATE / 2))
                } catch (error: Throwable) {
                    failure = error
                }
            }
        }

        /** 16-bit mono at 16 kHz, as the recorder reads it. */
        fun feed(
            pcm: ByteArray,
            count: Int,
        ) {
            val samples = FloatArray(count / 2) { i -> ((pcm[2 * i].toInt() and 0xFF) or (pcm[2 * i + 1].toInt() shl 8)) / 32768f }
            later {
                if (session == 0L) return@execute
                try {
                    push(samples)
                } catch (error: Throwable) {
                    failure = error
                    end()
                    return@execute
                }
                val now = "$settled|$tentative"
                if (now != shown) {
                    shown = now
                    onText(settled.toString().trim(), tentative.trim())
                }
            }
        }

        /** The whole text, once everything fed so far has been heard. */
        fun finish(): String {
            val result: Future<String> =
                worker.submit(
                    Callable {
                        failure?.let { throw it }
                        // Closed under the take (the model was switched): the caller has the recording and another model.
                        check(session != 0L) { "TinyASR take was closed" }
                        take(nativeFinish(session))
                        end()
                        settled.toString().trim()
                    },
                )
            return try {
                result.get()
            } catch (error: java.util.concurrent.ExecutionException) {
                throw error.cause ?: error
            }
        }

        fun cancel() {
            later { end() }
        }

        internal fun end() {
            if (session != 0L) nativeSessionFree(session)
            session = 0L
            if (open === this) open = null
        }

        private fun push(samples: FloatArray) {
            var from = 0
            while (from < samples.size) {
                val to = minOf(samples.size, from + STEP)
                take(nativePush(session, samples.copyOfRange(from, to), to - from))
                from = to
            }
        }

        private fun take(json: ByteArray?) {
            val events = JSONArray(String(json ?: return, Charsets.UTF_8))
            for (i in 0 until events.length()) {
                val event = events.getJSONObject(i)
                when (event.getString("type")) {
                    "commit" -> {
                        settled.append(words(event.optJSONArray("words")))
                        tentative = ""
                    }
                    "replace" -> {
                        settled.setLength(0)
                        settled.append(words(event.optJSONArray("words")))
                        tentative = ""
                    }
                    "partial" -> tentative = words(event.optJSONArray("open")) + words(event.optJSONArray("tail"))
                }
            }
        }

        /** Each word carries the space before it. */
        private fun words(list: JSONArray?): String =
            buildString {
                for (i in 0 until (list?.length() ?: 0)) {
                    val word = list!!.getJSONObject(i)
                    if (!word.optBoolean("join")) append(' ')
                    append(word.getString("text"))
                }
            }
    }

    private external fun nativeLoad(
        asr: ByteArray,
        vad: ByteArray,
        threads: Int,
    ): Long

    private external fun nativeFree(models: Long)

    private external fun nativeSession(models: Long): Long

    private external fun nativePush(
        session: Long,
        pcm: FloatArray,
        count: Int,
    ): ByteArray?

    private external fun nativeFinish(session: Long): ByteArray?

    private external fun nativeSessionFree(session: Long)

    companion object {
        private const val STEP = 1600

        private val loadLibrary by lazy { System.loadLibrary("tinyjni") }

        /** The library is built for ARM phones; an emulator on a PC has none. */
        val supported: Boolean
            get() = Build.SUPPORTED_ABIS.any { it == "arm64-v8a" || it == "armeabi-v7a" }
    }
}
