package ru.gigapisar.overlay

import kotlinx.coroutines.flow.MutableStateFlow

/**
 * The size being picked in the settings, while the slider is moving. The settings screen and
 * the accessibility service live in one process, so a plain flow carries it: the service shows
 * the real floating button at that size for a moment, over whatever is on screen.
 */
object FabPreview {
    val scale = MutableStateFlow<Float?>(null)

    /** The settings page of the floating button is on screen: the button stays out to try. */
    val onPage = MutableStateFlow(false)

    /** The same for the buttons after a dictation. */
    val choicesScale = MutableStateFlow<Float?>(null)

    /** The same for the density of the glass. */
    val opacity = MutableStateFlow<Float?>(null)
}
