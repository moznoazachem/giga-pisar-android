package ru.gigapisar.share

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.net.Uri
import android.os.Binder
import android.os.Bundle
import android.os.ParcelFileDescriptor
import ru.gigapisar.audio.AudioRecorder
import ru.gigapisar.brain.BrainProviders
import ru.gigapisar.brain.KeyVault
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Speech recognition for our other apps (Vahter): they hand over a recording, Pisar returns
 * the text, so GigaAM is downloaded and loaded once on the phone. Only trusted callers
 * ([Trust]); the audio comes through a pipe, is recognized on the phone and is not kept.
 *
 *   call("status")                         -> ready: Boolean, api: Int
 *   call("transcribe", extras{pcm: pipe})  -> text: String | error: String
 *   call("brain_has", extras{provider})    -> has: Boolean
 *   call("brain_key", extras{provider})    -> key: String?
 * The pipe carries raw PCM: 16 kHz, mono, 16 bit, little endian.
 */
class SpeechProvider : ContentProvider() {
    override fun onCreate(): Boolean = true

    override fun call(
        method: String,
        arg: String?,
        extras: Bundle?,
    ): Bundle? {
        val context = context ?: return null
        if (!Trust.uidTrusted(context, Binder.getCallingUid())) throw SecurityException("Not a trusted app")
        return when (method) {
            "status" ->
                Bundle().apply {
                    putBoolean("ready", SharedSpeech.manager(context).isNewInstalled())
                    putInt("api", API)
                }
            // The guest's user started speaking: load the model while they talk. Answers at once.
            "prepare" ->
                Bundle().apply {
                    val ready = SharedSpeech.manager(context).isNewInstalled()
                    if (ready) SharedSpeech.prepareForGuest(context)
                    putBoolean("ready", ready)
                }
            "transcribe" -> transcribe(extras)
            // The key of a cloud Brain service, so that it is not typed twice. The other app
            // asks whether there is one, and takes it only when its user presses a button.
            "brain_has" -> Bundle().apply { putBoolean("has", brainKey(extras) != null) }
            "brain_key" -> Bundle().apply { putString("key", brainKey(extras)) }
            else -> null
        }
    }

    /** Only the services Pisar itself knows, and never a local or a custom one: those have no key to lend. */
    private fun brainKey(extras: Bundle?): String? {
        val id = extras?.getString("provider") ?: return null
        val provider = BrainProviders.all.firstOrNull { it.id == id && !it.local && !it.custom } ?: return null
        return KeyVault.load(context!!, provider.id)?.takeIf { it.isNotBlank() }
    }

    private fun transcribe(extras: Bundle?): Bundle {
        val context = context!!
        val out = Bundle()
        val pipe =
            if (android.os.Build.VERSION.SDK_INT >= 33) {
                extras?.getParcelable("pcm", ParcelFileDescriptor::class.java)
            } else {
                @Suppress("DEPRECATION")
                extras?.getParcelable("pcm")
            }
        if (pipe == null) return out.apply { putString("error", "no audio") }
        try {
            if (!SharedSpeech.manager(context).isNewInstalled()) return out.apply { putString("error", "no model") }
            // Straight into samples: a long take must not sit in memory three times over.
            var pcm = ShortArray(AudioRecorder.SAMPLE_RATE * 30)
            var count = 0
            ParcelFileDescriptor.AutoCloseInputStream(pipe).use { input ->
                val buffer = ByteArray(64 * 1024)
                var held = 0
                while (true) {
                    val n = input.read(buffer, held, buffer.size - held)
                    if (n < 0) break
                    val have = held + n
                    val samples = have / 2
                    require((count + samples) * 2L <= MAX_BYTES) { "Audio is too long" }
                    if (count + samples > pcm.size) pcm = pcm.copyOf(maxOf(pcm.size * 2, count + samples))
                    ByteBuffer
                        .wrap(buffer, 0, samples * 2)
                        .order(ByteOrder.LITTLE_ENDIAN)
                        .asShortBuffer()
                        .get(pcm, count, samples)
                    count += samples
                    // An odd byte waits for its pair in the next read.
                    held = have - samples * 2
                    if (held == 1) buffer[0] = buffer[have - 1]
                }
            }
            pcm = pcm.copyOf(count)
            // A guest's take never jumps the queue of the caller's identity: recognition needs none of it.
            val token = Binder.clearCallingIdentity()
            try {
                out.putString("text", if (pcm.isEmpty()) "" else SharedSpeech.transcribeForGuest(context, pcm))
            } finally {
                Binder.restoreCallingIdentity(token)
            }
        } catch (e: Throwable) {
            out.putString("error", e.message ?: e.javaClass.simpleName)
        }
        return out
    }

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor? = null

    override fun getType(uri: Uri): String? = null

    override fun insert(
        uri: Uri,
        values: ContentValues?,
    ): Uri? = null

    override fun delete(
        uri: Uri,
        selection: String?,
        selectionArgs: Array<out String>?,
    ): Int = 0

    override fun update(
        uri: Uri,
        values: ContentValues?,
        selection: String?,
        selectionArgs: Array<out String>?,
    ): Int = 0

    private companion object {
        const val API = 1

        /** Ten minutes of sound: twice the longest take Vahter records. */
        const val MAX_BYTES = AudioRecorder.SAMPLE_RATE * 2 * 600
    }
}
