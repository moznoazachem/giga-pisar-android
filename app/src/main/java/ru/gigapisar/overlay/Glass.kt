package ru.gigapisar.overlay

import ru.gigapisar.settings.SettingsRepository

/** The clear glass of the floating button: how dense it is (the setting) and its icon blue. */
object Glass {
    /** 0 is clear; set from the settings, read at every draw. */
    @Volatile var opacity = SettingsRepository.FAB_OPACITY_DEFAULT

    /** The blue of icons on glass, with a light halo around them. */
    const val ICON = 0xFF2F6BE8.toInt()
    const val HALO = 0xF2FFFFFF.toInt()
}
