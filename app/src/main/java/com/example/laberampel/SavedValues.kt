package com.example.laberampel

import androidx.lifecycle.SavedStateHandle

/**
 * The saved-state map behind [SessionState] and [SpeakerIdentities] (DEVELOPMENT_PLAN.md §49):
 * the keys `onSaveInstanceState` used before §46, so process death loses nothing it did not lose
 * before. [HandleSavedValues] is a [SavedStateHandle]; the JVM tests use a plain map and read it
 * back through a second holder to play the restore.
 */
interface SavedValues {
    operator fun <T> get(key: String): T?
    operator fun set(key: String, value: Any?)
}

class HandleSavedValues(private val handle: SavedStateHandle) : SavedValues {
    override fun <T> get(key: String): T? = handle[key]
    override fun set(key: String, value: Any?) {
        handle[key] = value
    }
}
