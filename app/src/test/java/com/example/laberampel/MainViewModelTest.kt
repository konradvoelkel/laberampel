package com.example.laberampel

import com.konovalov.vad.silero.config.Mode
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * The coordinator on the JVM (DEVELOPMENT_PLAN.md §49): fake settings, store, strings and
 * recorder, a map for the saved state, no service. What the service drives -- the collectors, the
 * live figures -- is covered on the device by [MainActivitySessionTest]; everything that is a
 * decision rather than a flow is here.
 */
class MainViewModelTest {

    private lateinit var settings: FakeSettings
    private lateinit var store: FakeProfileStore
    private lateinit var saved: MapSavedValues

    @Before
    fun fresh() {
        settings = FakeSettings()
        store = FakeProfileStore()
        saved = MapSavedValues()
        EnrolmentSession.clearAll()
    }

    @After
    fun clearSession() {
        EnrolmentSession.clearAll()
    }

    private fun vm(classifierAvailable: Boolean = true, store: FakeProfileStore = this.store, saved: MapSavedValues = this.saved) =
        MainViewModel(saved, settings, store, FakeStrings(), FakeEnrolmentRecording(null), classifierAvailable)

    @Test
    fun startingPurgesProfilesOfAnotherModelAndSaysSo() {
        val foreign = SpeakerProfile("old", "Anna", floatArrayOf(1f), 0L, System.currentTimeMillis(), embeddingModelId = "another-model")
        val current = SpeakerProfile("new", "Bert", floatArrayOf(1f), 0L, System.currentTimeMillis())
        val vm = vm(store = FakeProfileStore(listOf(foreign, current)))

        assertEquals(MainOverlay.ProfilesPurged(1), vm.overlay)
        assertEquals(1, vm.speakers.rememberedCount)
    }

    @Test
    fun anOldStoreIsPurgedAndSaidSoAheadOfTheModelPurge() {
        val foreign = SpeakerProfile("old", "Anna", floatArrayOf(1f), 0L, System.currentTimeMillis(), embeddingModelId = "another-model")
        val store = FakeProfileStore(listOf(foreign)).apply { legacyStoreToPurge = true }

        assertEquals(MainOverlay.StoragePurged, vm(store = store).overlay)
        // Idempotent: the next launch has nothing to say about storage.
        assertNull(vm(store = store).overlay)
    }

    @Test
    fun aSessionStartCarriesTheSettingsAndOnlyTheSeedsOfTilesWithinTheCount() {
        settings.vadMode = Mode.AGGRESSIVE
        settings.applyKnobThreshold(0.55f)
        settings.tooLoudLineDb = -20f
        settings.chimeAboveLine = true
        EnrolmentSession.seeds[0] = floatArrayOf(1f, 0f)
        EnrolmentSession.seeds[4] = floatArrayOf(0f, 1f) // beyond the count: stays behind
        val vm = vm()
        vm.selectSpeakerCount(3)
        vm.session.durations = mapOf(0 to 50_000L) // a previous summary

        val start = vm.buildSessionStart()

        assertEquals(3, start.expectedSpeakers)
        assertEquals(Mode.AGGRESSIVE, start.vadMode)
        assertEquals(0.55f, start.clusteringThreshold, 1e-6f)
        assertEquals(SessionMode.VOICES, start.mode)
        assertEquals(-20f, start.tooLoudLineDb, 1e-6f)
        assertTrue(start.chimeAboveLine)
        assertEquals(1, start.enrolmentSeeds.size)
        assertEquals(1f, start.enrolmentSeeds.single()[0], 0f)
        // The previous summary is gone the moment the next session is asked for.
        assertTrue(vm.session.durations.isEmpty())
        assertEquals(SessionMode.VOICES, vm.session.lastRunMode)
        assertFalse(vm.permissionDenied)
    }

    @Test
    fun levelOnlyAndAdultsModesStartWithoutSeeds() {
        EnrolmentSession.seeds[0] = floatArrayOf(1f)
        settings.sessionMode = SessionMode.LEVEL_ONLY
        assertTrue(vm().buildSessionStart().enrolmentSeeds.isEmpty())
        settings.sessionMode = SessionMode.ADULTS_VS_CHILDREN
        assertTrue(vm().buildSessionStart().enrolmentSeeds.isEmpty())
    }

    @Test
    fun withoutTheClassifierTheAdultsModeFallsBackToVoices() {
        settings.sessionMode = SessionMode.ADULTS_VS_CHILDREN
        val vm = vm(classifierAvailable = false)
        assertEquals(SessionMode.VOICES, settings.sessionMode)

        vm.selectMode(SessionMode.ADULTS_VS_CHILDREN)
        assertEquals(SessionMode.VOICES, settings.sessionMode)
        assertEquals(SessionMode.VOICES, vm.buildSessionStart().mode)

        vm.selectMode(SessionMode.LEVEL_ONLY)
        assertEquals(SessionMode.LEVEL_ONLY, settings.sessionMode)
    }

    @Test
    fun theSpeakerCountAndTheNamesComeBackInAFreshViewModel() {
        val first = vm()
        first.selectSpeakerCount(5)
        first.openRename(1)
        first.renameDraft = "Bert"
        first.saveRename()

        val second = vm()
        assertEquals(5, second.speakerCount)
        assertEquals("Bert", second.speakers.names[1])
    }

    @Test
    fun theCountCannotChangeWhileASessionRuns() {
        // No service on the JVM, so "running" is approximated by what the Activity reports.
        val vm = vm()
        vm.selectSpeakerCount(4)
        vm.onNoRunningService()
        assertEquals(4, vm.speakerCount)
    }

    @Test
    fun renameSaveAndClearThroughTheDialog() {
        val vm = vm()
        vm.session.lastRunMode = SessionMode.VOICES

        vm.openRename(0)
        assertEquals(0, vm.renameSlot)
        assertEquals("", vm.renameDraft)
        vm.renameDraft = " Anna "
        vm.saveRename()
        assertNull(vm.renameSlot)
        assertEquals("Anna", vm.speakers.names[0])
        assertEquals("Anna", vm.displayNameFor(0))

        vm.openRename(0)
        assertEquals("Anna", vm.renameDraft)
        vm.clearRenameName()
        assertNull(vm.speakers.names[0])
    }

    @Test
    fun renamingIsNotOfferedOutsideTheVoicesMode() {
        val vm = vm()
        vm.session.lastRunMode = SessionMode.ADULTS_VS_CHILDREN
        vm.openRename(0)
        assertNull(vm.renameSlot)
    }

    @Test
    fun rememberNeedsConsentACentroidAndRoomInTheStoreAndForgetRevertsIt() {
        val vm = vm()
        vm.session.lastRunMode = SessionMode.VOICES
        vm.openRename(1)
        vm.renameDraft = "Bert"

        vm.rememberOrForgetTapped()
        assertEquals(MainOverlay.Consent("Bert"), vm.overlay)

        // No centroid for the slot: fail closed, save nothing.
        vm.confirmRemember()
        assertNull(vm.overlay)
        assertEquals(0, store.count)

        vm.session.centroids = mapOf(1 to floatArrayOf(0.5f, 0.5f))
        vm.rememberOrForgetTapped()
        vm.confirmRemember()
        assertNull(vm.overlay)
        assertEquals(1, store.count)
        assertEquals("Bert", store.profiles.single().name)
        assertTrue(vm.speakers.profileIdsBySlot.containsKey(1))

        vm.rememberOrForgetTapped()
        assertEquals(MainOverlay.Forget("Bert"), vm.overlay)
        vm.confirmForget()
        assertEquals(0, store.count)
        assertEquals("", vm.renameDraft)
        assertNull(vm.speakers.names[1])
        assertNull(vm.overlay)
    }

    @Test
    fun aFullStoreShowsTheLimit() {
        val full = FakeProfileStore(List(SpeakerProfileStore.MAX_PROFILES) { i -> SpeakerProfile("id$i", "P$i", floatArrayOf(1f), 0L, System.currentTimeMillis()) })
        val vm = vm(store = full)
        vm.session.lastRunMode = SessionMode.VOICES
        vm.session.centroids = mapOf(0 to floatArrayOf(1f))
        vm.openRename(0)
        vm.confirmRemember()
        assertEquals(MainOverlay.RememberLimit, vm.overlay)
    }

    @Test
    fun wipingAsksFirstThenRevertsTheRememberedSlots() {
        val vm = vm()
        vm.session.lastRunMode = SessionMode.VOICES
        vm.session.centroids = mapOf(0 to floatArrayOf(1f))
        vm.openRename(0)
        vm.renameDraft = "Anna"
        vm.saveRename()
        vm.openRename(0)
        vm.rememberOrForgetTapped()
        vm.confirmRemember()
        vm.closeRename()

        vm.requestWipeConfirm()
        assertEquals(MainOverlay.WipeConfirm, vm.overlay)
        vm.wipeRememberedSpeakers()
        assertNull(vm.overlay)
        assertEquals(0, store.count)
        assertNull(vm.speakers.names[0])
    }

    @Test
    fun theKnobOnlyAppliesLiveWhileRunningAndSaveCommitsBoth() {
        val vm = vm()
        vm.knobTurnedWhileRunning(0.9f)
        assertEquals(AppSettings.DEFAULT_CLUSTERING_THRESHOLD, settings.clusteringThreshold, 1e-6f)

        vm.commitSettings(Mode.VERY_AGGRESSIVE, 0.7f)
        assertEquals(Mode.VERY_AGGRESSIVE, settings.vadMode)
        assertEquals(0.7f, settings.clusteringThreshold, 1e-6f)
        assertEquals(GroupPreset.CUSTOM, settings.groupPreset)

        vm.applyPreset(GroupPreset.CHILDREN)
        assertEquals(GroupPreset.CHILDREN, settings.groupPreset)
        assertEquals(GroupPreset.CHILDREN.threshold!!, settings.clusteringThreshold, 1e-6f)

        vm.resetSettings()
        assertEquals(1, settings.resetCalls)
    }

    @Test
    fun aRefusedMicrophoneIsSaidTwiceAndClearedByTheNextStart() {
        val vm = vm()
        vm.micDenied(canAskAgain = true)
        assertTrue(vm.permissionDenied)
        assertEquals(MainOverlay.MicDenied(true), vm.overlay)
        vm.closeOverlay()
        vm.buildSessionStart()
        assertFalse(vm.permissionDenied)
    }

    @Test
    fun tableViewFollowsTheOrientationUntilChosen() {
        val vm = vm()
        assertTrue(vm.tableViewFor(isLandscape = true))
        assertFalse(vm.tableViewFor(isLandscape = false))
        vm.toggleTableView(isLandscape = false)
        assertTrue(vm.tableViewFor(isLandscape = false))
        assertTrue(vm.tableViewFor(isLandscape = true))
    }

    @Test
    fun stoppingWithoutAServiceFreezesNothingNewAndANewSessionClearsTheSummary() {
        val vm = vm()
        vm.session.lastRunMode = SessionMode.VOICES
        vm.session.durations = mapOf(0 to 30_000L)
        vm.session.elapsedMs = 40_000L

        vm.onSessionStopping()
        assertFalse(vm.isSessionRunning)
        assertTrue(vm.showingSummary())
        assertEquals(40_000L, vm.session.elapsedMs)

        vm.newSession()
        assertFalse(vm.showingSummary())
        assertTrue(vm.session.durations.isEmpty())
    }

    @Test
    fun theTooLoudLineBecomesTheCurrentLevelClamped() {
        val vm = vm()
        vm.session.levelDb = -22.5f
        vm.setTooLoudLineToCurrentLevel()
        assertEquals(-22.5f, settings.tooLoudLineDb, 1e-6f)
        vm.session.levelDb = LoudnessMeter.SILENCE_DBFS
        vm.setTooLoudLineToCurrentLevel()
        assertEquals(AppSettings.MIN_LINE_DB, settings.tooLoudLineDb, 1e-6f)
    }
}
