package ru.gigapisar.share

import android.content.Context
import android.os.Handler
import android.os.HandlerThread
import ru.gigapisar.model.ModelManager
import ru.gigapisar.speech.GigaAmOnnxRecognizer

/**
 * One recognizer for the whole process: the dictation service and the speech shared with
 * trusted apps ([SpeechProvider]) use the same loaded model, never two copies in memory.
 */
object SharedSpeech {
    private const val IDLE_CLOSE_MS = 90_000L

    private var manager: ModelManager? = null
    private var recognizer: GigaAmOnnxRecognizer? = null
    private val idle by lazy { Handler(HandlerThread("shared-speech-idle").apply { start() }.looper) }

    /** The dictation service runs on this model: it stays loaded for it. False with TinyASR chosen. */
    @Volatile
    var serviceAlive = false
        private set

    fun keepForService(keep: Boolean) {
        serviceAlive = keep
        if (!keep) scheduleClose()
    }

    @Synchronized
    fun manager(context: Context): ModelManager = manager ?: ModelManager(context.applicationContext).also { manager = it }

    @Synchronized
    fun recognizer(context: Context): GigaAmOnnxRecognizer =
        recognizer ?: GigaAmOnnxRecognizer(context.applicationContext, manager(context)).also { recognizer = it }

    /** The service stops: free the model unless a guest is still using it (then the idle timer frees it). */
    fun serviceGone() {
        serviceAlive = false
        scheduleClose()
    }

    /** Recognition for another app. Without the service the model is unloaded after a quiet while. */
    fun transcribeForGuest(
        context: Context,
        pcm: ShortArray,
    ): String {
        idle.removeCallbacksAndMessages(null)
        try {
            return recognizer(context).transcribe(pcm)
        } finally {
            if (!serviceAlive) scheduleClose()
        }
    }

    /**
     * A guest is about to send a take (its user has started speaking): load the model now, in
     * the background, and keep it for the quiet while that follows.
     */
    fun prepareForGuest(context: Context) {
        idle.removeCallbacksAndMessages(null)
        idle.post {
            runCatching { recognizer(context).prepare() }
            if (!serviceAlive) scheduleClose()
        }
    }

    fun scheduleCloseIfUnused() {
        if (!serviceAlive) scheduleClose()
    }

    private fun scheduleClose() {
        idle.removeCallbacksAndMessages(null)
        idle.postDelayed({ if (!serviceAlive) synchronized(this) { recognizer?.close() } }, IDLE_CLOSE_MS)
    }
}
