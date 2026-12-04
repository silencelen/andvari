package io.silencelen.andvari.core.iphone

/**
 * The appearance this device keeps for the app, as Android's Settings offers it: Auto follows the phone's own light or
 * dark setting, Light and Dark hold one. It is the device's own choice, kept by the phone outside the account: the
 * shared code reads it from the phone at each drawing of Settings and hands a new choice straight back to the phone
 * ([IphoneTrustModel]'s keptAppearance and keepAppearance), keeping none of it and sending none of it to the engine.
 * [kept] is the plain value the phone keeps for the choice, the raw value of its own earlier screens' setting.
 */
enum class IphoneAppearance(val kept: String) {
    AUTO("system"),
    LIGHT("light"),
    DARK("dark");

    companion object {
        /** The choice a kept value names; a missing, empty or unknown value is [AUTO]. */
        fun of(kept: String?): IphoneAppearance = entries.firstOrNull { it.kept == kept } ?: AUTO
    }
}
