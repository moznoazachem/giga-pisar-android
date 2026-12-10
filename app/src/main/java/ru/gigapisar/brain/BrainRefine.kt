package ru.gigapisar.brain

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import ru.gigapisar.settings.SettingsRepository

/**
 * "Is this what you meant?": what the person wrote or dictated about themselves, or for a button
 * of their own, the Brain turns into a tidy note or a clear instruction to offer back. It goes
 * to the service the dictations already go to, and only when the person saves.
 */
object BrainRefine {
    enum class Kind { ABOUT, BUTTON }

    private const val ABOUT_PROMPT =
        "Человек своими словами написал или надиктовал справку о себе для помощника, который правит его диктовки. " +
            "Перепиши её в аккуратную короткую справку: кто он и чем занимается, слова и термины его дела, " +
            "имена, названия и как их писать, какие ошибки распознавания у него бывают. " +
            "Сохрани все факты, имена и написания как есть. Ничего не выдумывай и не добавляй от себя. " +
            "Убери слова-паразиты, оговорки и повторы. Пиши короткими строками, на том же языке, что и справка. " +
            "В ответе только текст справки, без вступлений и пояснений."

    private const val BUTTON_PROMPT =
        "Человек своими словами описал кнопку, которая переделывает его надиктованный текст. " +
            "Сформулируй из этого чёткую инструкцию для нейросети в одно-три предложения, начиная с глагола " +
            "(«Перепиши…», «Переведи…», «Сократи…»). Сохрани всё, чего он хочет: тон, обращение, язык, сленг, длину. " +
            "Ничего не добавляй от себя. Пиши на том же языке, что и описание. " +
            "В ответе только инструкция, без вступлений и пояснений."

    private const val TIMEOUT_MS = 25_000

    /** Whether a service is set up to ask. */
    suspend fun available(context: Context): Boolean = target(context) != null

    /** The Brain's version of [text], or null when there is no Brain. Throws [BrainException] on failure. */
    suspend fun refine(
        context: Context,
        text: String,
        kind: Kind,
    ): String? {
        val (provider, key, model) = target(context) ?: return null
        val prompt = if (kind == Kind.ABOUT) ABOUT_PROMPT else BUTTON_PROMPT
        val answer =
            withContext(Dispatchers.IO) {
                BrainClient.complete(provider, key, model, prompt, text.trim(), TIMEOUT_MS)
            }.trim()
        if (answer.isEmpty() || answer.length > maxOf(4000, text.length * 4)) {
            throw BrainException(say("Мозг ответил что-то не то", "the Brain's answer does not look right"))
        }
        return answer
    }

    private suspend fun target(context: Context): Triple<BrainProvider, String, String>? {
        val settings = SettingsRepository.brain(context).first()
        if (!settings.on) return null
        val listed = BrainProviders.byId(settings.providerId) ?: return null
        val provider = BrainProviders.endpoint(listed, settings.ollamaUrl, settings.customUrl) ?: return null
        val model = settings.model ?: return null
        val key = KeyVault.load(context, provider.id) ?: if (provider.local || provider.custom) "" else return null
        return Triple(provider, key, model)
    }
}
