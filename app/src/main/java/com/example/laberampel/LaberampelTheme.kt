package com.example.laberampel

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.colorResource

/**
 * The brand theme for Compose (DEVELOPMENT_PLAN.md §38, §46). Same roles the XML theme set until
 * the §46 migration -- primary and secondary with their containers, light and dark -- and the
 * same source: every value is read from `colors.xml`, which `tools/brand_palette.py` derives from
 * the owner's OKLCH system. Nothing here types a hex. The remaining Material 3 roles (surfaces,
 * outlines, error) stay at the Material 3 baseline, exactly as `Theme.Material3.DayNight` left
 * them before.
 *
 * No dynamic colour: the app's colour is the brand, not the wallpaper (§38).
 */
@Composable
fun LaberampelTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit,
) {
    val colorScheme = if (darkTheme) {
        darkColorScheme(
            primary = colorResource(R.color.brand_primary_dark),
            onPrimary = colorResource(R.color.brand_on_primary_dark),
            primaryContainer = colorResource(R.color.brand_primary_container_dark),
            onPrimaryContainer = colorResource(R.color.brand_on_primary_container_dark),
            secondary = colorResource(R.color.brand_secondary_dark),
            onSecondary = colorResource(R.color.brand_on_secondary_dark),
            secondaryContainer = colorResource(R.color.brand_secondary_container_dark),
            onSecondaryContainer = colorResource(R.color.brand_on_secondary_container_dark),
        )
    } else {
        lightColorScheme(
            primary = colorResource(R.color.brand_primary),
            onPrimary = colorResource(R.color.brand_on_primary),
            primaryContainer = colorResource(R.color.brand_primary_container),
            onPrimaryContainer = colorResource(R.color.brand_on_primary_container),
            secondary = colorResource(R.color.brand_secondary),
            onSecondary = colorResource(R.color.brand_on_secondary),
            secondaryContainer = colorResource(R.color.brand_secondary_container),
            onSecondaryContainer = colorResource(R.color.brand_on_secondary_container),
        )
    }
    MaterialTheme(colorScheme = colorScheme, content = content)
}

/** Test tags shared by the UI and the instrumented tests (§46.5). Not user-visible. */
object TestTags {
    const val TOOLBAR = "toolbar"
    const val SETUP_HEADLINE = "setupHeadline"
    const val SPEAKER_COUNT_CHIPS = "speakerCountChips"
    const val SPEAKER_COUNT_CHIP = "speakerCountChip" // + count
    const val STATUS = "status"
    const val RECORD_BUTTON = "record"
    const val PRIVACY_NOTE = "privacyNote"
    const val NEW_SESSION = "newSession"
    const val ACTION_SETTINGS = "actionSettings"
    const val SETTINGS_VAD_GROUP = "vadModeGroup"
    const val SETTINGS_KNOB = "knobThreshold"
    const val SETTINGS_CHIME = "chimeAboveLine"
    const val SETTINGS_LICENSES = "openSourceLicenses"
    const val SETTINGS_WEBSITE = "website"
    const val SETTINGS_WEBSITE_HINT = "websiteHint"
    const val SETTINGS_SCROLL = "settingsScroll"
    const val ENROLMENT_TILE_NAME = "enrolmentTileName" // + tile
    const val SETTINGS_SAVE = "settingsSave"
    const val RENAME_FIELD = "renameField"
    const val RENAME_SAVE = "renameSave"
    const val RENAME_COLOR = "renameColor"
    const val RENAME_REMEMBER = "renameRemember"
    const val CONSENT_CHECKBOX = "consentCheckbox"
    const val CONSENT_CONFIRM = "consentConfirm"
    const val FORGET_CONFIRM = "forgetConfirm"
}
