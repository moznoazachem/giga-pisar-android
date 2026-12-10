package ru.gigapisar.settings

import android.app.LocaleManager
import android.content.Context
import android.os.Build
import android.content.res.Configuration
import java.util.Locale

/**
 * Interface language: the phone's own by default, or Russian or English picked in the
 * settings. Kept in plain SharedPreferences, not DataStore: it is needed synchronously
 * while an activity or the service is being created.
 */
object AppLanguage {
    const val SYSTEM = "system"
    const val RUSSIAN = "ru"
    const val ENGLISH = "en"

    private const val PREFS = "giga_pisar_language"
    private const val KEY = "language"

    fun get(context: Context): String =
        context.applicationContext
            .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY, SYSTEM) ?: SYSTEM

    fun set(
        context: Context,
        language: String,
    ) {
        context.applicationContext
            .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY, language)
            .apply()
    }

    /** The context to take strings from: [base] itself for the system language, else one in the chosen language. */
    fun wrap(base: Context): Context {
        val language = get(base)
        // Left to the system: Android may still hold a language for this app alone (its
        // per-app language setting). Activities get it by themselves, the service does not.
        val locale =
            if (language == SYSTEM) perApp(base) ?: return base else Locale.forLanguageTag(language)
        val config = Configuration(base.resources.configuration)
        config.setLocale(locale)
        return base.createConfigurationContext(config)
    }

    /** Whether the interface is Russian right now: texts built in code (Brain errors) follow it too. */
    fun isRussian(context: Context): Boolean =
        when (get(context)) {
            RUSSIAN -> true
            ENGLISH -> false
            else -> (perApp(context) ?: Locale.getDefault()).language == "ru"
        }

    /** The language picked for this app alone in Android's settings, if any (Android 13 and up). */
    private fun perApp(context: Context): Locale? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return null
        val locales = context.getSystemService(LocaleManager::class.java)?.applicationLocales ?: return null
        return if (locales.isEmpty) null else locales[0]
    }
}
