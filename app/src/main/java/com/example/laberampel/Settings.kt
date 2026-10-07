package com.example.laberampel

import com.konovalov.vad.silero.config.Mode

/**
 * The app's settings as the screen and the ViewModel see them (DEVELOPMENT_PLAN.md §49). Every
 * property is observable: [AppSettings] backs each with snapshot state written through to
 * SharedPreferences, the test fake with plain snapshot state, so a composable that reads
 * `settings.sessionMode` recomposes when it changes and nothing has to be mirrored by hand --
 * which is what the ViewModel did with ten properties and three sync functions until §49.
 */
interface Settings {
    var vadMode: Mode
    var clusteringThreshold: Float
    val groupPreset: GroupPreset

    /** Selects a preset *and* moves the threshold to it in one step. Returns the threshold now in force. */
    fun applyGroupPreset(preset: GroupPreset): Float

    /** The knob was turned: the threshold is whatever it says and the preset becomes CUSTOM,
     * unless the knob happens to sit exactly on a named preset, which is then named honestly. */
    fun applyKnobThreshold(threshold: Float)

    var sessionMode: SessionMode

    fun showLoudness(mode: SessionMode): Boolean
    fun setShowLoudness(mode: SessionMode, show: Boolean)

    var tooLoudLineDb: Float
    var chimeAboveLine: Boolean

    /** Table view (§34.7): the stored choice, or null when none was ever made -- then the
     * orientation decides, see [tableView]. */
    val tableViewOverride: Boolean?
    fun setTableView(enabled: Boolean)

    var dimWhileRunning: Boolean
    var audioSource: Int
    var profilingEnabled: Boolean

    fun resetToDefaults()
}

/** Landscape -- the tabletop orientation -- defaults to the ring and portrait to the list (§34.7). */
fun Settings.tableView(isLandscape: Boolean): Boolean = tableViewOverride ?: isLandscape
