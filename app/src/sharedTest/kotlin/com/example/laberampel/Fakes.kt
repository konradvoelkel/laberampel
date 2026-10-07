package com.example.laberampel

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.konovalov.vad.silero.config.Mode
import java.util.UUID

/*
 * The fakes behind the JVM and the instrumented tests (DEVELOPMENT_PLAN.md §49): the same shape
 * as the real Settings, ProfileStore, Strings, SavedValues and EnrolmentRecording, with nothing
 * underneath them. Shared by both source sets through src/sharedTest (app/build.gradle.kts).
 */

/** [Settings] as plain snapshot state, defaults as [AppSettings] has them. */
class FakeSettings : Settings {
    override var vadMode: Mode by mutableStateOf(AppSettings.DEFAULT_VAD_MODE)

    private var thresholdState by mutableFloatStateOf(AppSettings.DEFAULT_CLUSTERING_THRESHOLD)
    override var clusteringThreshold: Float
        get() = thresholdState
        set(value) { thresholdState = value.coerceIn(0f, 1f) }

    private var presetState by mutableStateOf(GroupPreset.matching(AppSettings.DEFAULT_CLUSTERING_THRESHOLD))
    override val groupPreset: GroupPreset get() = presetState

    override fun applyGroupPreset(preset: GroupPreset): Float {
        val threshold = preset.thresholdFor(clusteringThreshold)
        presetState = preset
        clusteringThreshold = threshold
        return threshold
    }

    override fun applyKnobThreshold(threshold: Float) {
        clusteringThreshold = threshold
        presetState = GroupPreset.matching(threshold)
    }

    override var sessionMode: SessionMode by mutableStateOf(SessionMode.VOICES)

    private val showLoudnessState = mutableStateMapOf<SessionMode, Boolean>()
    override fun showLoudness(mode: SessionMode): Boolean = showLoudnessState[mode] ?: mode.showsLoudnessByDefault
    override fun setShowLoudness(mode: SessionMode, show: Boolean) { showLoudnessState[mode] = show }

    private var tooLoudLineState by mutableFloatStateOf(AppSettings.DEFAULT_TOO_LOUD_LINE_DB)
    override var tooLoudLineDb: Float
        get() = tooLoudLineState
        set(value) { tooLoudLineState = value.coerceIn(AppSettings.MIN_LINE_DB, AppSettings.MAX_LINE_DB) }

    override var chimeAboveLine: Boolean by mutableStateOf(false)

    private var tableViewState: Boolean? by mutableStateOf(null)
    override val tableViewOverride: Boolean? get() = tableViewState
    override fun setTableView(enabled: Boolean) { tableViewState = enabled }

    override var dimWhileRunning: Boolean by mutableStateOf(true)
    override var audioSource: Int by mutableIntStateOf(AppSettings.DEFAULT_AUDIO_SOURCE)
    override var profilingEnabled: Boolean by mutableStateOf(false)

    var resetCalls = 0
        private set

    override fun resetToDefaults() {
        resetCalls++
        vadMode = AppSettings.DEFAULT_VAD_MODE
        thresholdState = AppSettings.DEFAULT_CLUSTERING_THRESHOLD
        presetState = GroupPreset.matching(AppSettings.DEFAULT_CLUSTERING_THRESHOLD)
        sessionMode = SessionMode.VOICES
        showLoudnessState.clear()
        tooLoudLineState = AppSettings.DEFAULT_TOO_LOUD_LINE_DB
        chimeAboveLine = false
        tableViewState = null
        dimWhileRunning = true
        audioSource = AppSettings.DEFAULT_AUDIO_SOURCE
        profilingEnabled = false
    }
}

/** [ProfileStore] as a list, with the cap and the model purge the real one has. */
class FakeProfileStore(initial: List<SpeakerProfile> = emptyList()) : ProfileStore {
    val profiles: MutableList<SpeakerProfile> = initial.toMutableList()
    val deleted = mutableListOf<String>()
    var wipes = 0
        private set

    override val count: Int get() = profiles.size
    override val isFull: Boolean get() = profiles.size >= SpeakerProfileStore.MAX_PROFILES
    override fun loadAll(): List<SpeakerProfile> = profiles.toList()

    override fun save(name: String, embedding: FloatArray, now: Long, preferredColor: Int?, embeddingModelId: String): String? {
        if (isFull) return null
        val id = UUID.randomUUID().toString()
        profiles += SpeakerProfile(id, name, embedding, now, now, preferredColor, embeddingModelId)
        return id
    }

    override fun delete(id: String) {
        profiles.removeAll { it.id == id }
        deleted += id
    }

    override fun updateColor(id: String, color: Int) {
        val i = profiles.indexOfFirst { it.id == id }
        if (i >= 0) profiles[i] = profiles[i].copy(preferredColor = color)
    }

    override fun wipeAll() {
        wipes++
        profiles.clear()
    }

    override fun markSeen(ids: Collection<String>, now: Long) {
        profiles.replaceAll { if (it.id in ids) it.copy(lastSeenAtMs = now) else it }
    }

    override fun purgeForeignModel(currentModelId: String): Int {
        val before = profiles.size
        profiles.retainAll { it.embeddingModelId == currentModelId }
        return before - profiles.size
    }

    /** Set by a test that wants the next purge to report an old store. */
    var legacyStoreToPurge = false

    override fun purgeLegacyStorage(): Boolean = legacyStoreToPurge.also { legacyStoreToPurge = false }

    override fun sweepExpired(now: Long, retentionMs: Long): Int {
        val before = profiles.size
        profiles.retainAll { now - it.lastSeenAtMs <= retentionMs }
        return before - profiles.size
    }
}

/** [Strings] that echo the id, so a JVM test can assert which resource was chosen without
 * resources: `"#2131689512(3)"` for id 2131689512 with argument 3. */
class FakeStrings : Strings {
    override fun get(id: Int, vararg args: Any): String = "#$id" + if (args.isEmpty()) "" else args.joinToString(",", "(", ")")
    override fun plural(id: Int, count: Int, vararg args: Any): String = "#$id×$count"
    override fun color(id: Int): Int = id
}

/** [SavedValues] on a map; a second holder on the same map plays the restore. */
class MapSavedValues(val map: MutableMap<String, Any?> = mutableMapOf()) : SavedValues {
    @Suppress("UNCHECKED_CAST")
    override fun <T> get(key: String): T? = map[key] as T?
    override fun set(key: String, value: Any?) { map[key] = value }
}

/** [EnrolmentRecording] that answers at once with [result]. */
class FakeEnrolmentRecording(private val result: EnrolmentRecorder.Result?) : EnrolmentRecording {
    var calls = 0
        private set
    override suspend fun record(onProgress: ((speechMs: Long) -> Unit)?): EnrolmentRecorder.Result? {
        calls++
        return result
    }
}
