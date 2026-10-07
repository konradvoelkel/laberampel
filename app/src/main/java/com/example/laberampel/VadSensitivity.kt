package com.example.laberampel

import androidx.annotation.StringRes
import com.konovalov.vad.silero.config.Mode

/**
 * The three background-noise settings a person can choose (DEVELOPMENT_PLAN.md §4, §51), as the
 * app's own type: the screen, the settings and the ViewModel speak this; only the service
 * boundary ([SessionStart.toIntent]) and the stored preference use the VAD library's [Mode], so
 * a change of VAD library touches one line here and nothing in the UI. The library's `OFF` is not
 * offered: it disables detection entirely, which is not a sensitivity.
 */
enum class VadSensitivity(val libraryMode: Mode, @StringRes val label: Int) {
    NORMAL(Mode.NORMAL, R.string.settings_vad_normal),
    NOISY(Mode.AGGRESSIVE, R.string.settings_vad_aggressive),
    VERY_NOISY(Mode.VERY_AGGRESSIVE, R.string.settings_vad_very_aggressive),
    ;

    companion object {
        /** The stored preference keeps the library's name (it always did), so an existing install
         * reads back unchanged; anything unknown is the default. */
        fun fromLibraryName(name: String?): VadSensitivity =
            entries.firstOrNull { it.libraryMode.name == name } ?: NORMAL
    }
}
