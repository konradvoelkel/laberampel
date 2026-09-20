package com.example.laberampel

import org.junit.Assert.assertEquals
import org.junit.Test

/** The preset → threshold mapping of DEVELOPMENT_PLAN.md §34.3, and its inverse for the chips. */
class GroupPresetTest {

    @Test
    fun namedPresetsMapToTheMeasuredThresholds() {
        assertEquals(0.40f, GroupPreset.ADULTS.thresholdFor(0.9f), 1e-6f)
        assertEquals(0.50f, GroupPreset.MIXED.thresholdFor(0.9f), 1e-6f)
        assertEquals(0.55f, GroupPreset.CHILDREN.thresholdFor(0.9f), 1e-6f)
    }

    @Test
    fun customUsesTheKnobValueClamped() {
        assertEquals(0.73f, GroupPreset.CUSTOM.thresholdFor(0.73f), 1e-6f)
        assertEquals(1f, GroupPreset.CUSTOM.thresholdFor(1.7f), 1e-6f)
        assertEquals(0f, GroupPreset.CUSTOM.thresholdFor(-0.2f), 1e-6f)
    }

    @Test
    fun adultsIsTheShippedDefaultThreshold() {
        // §28: the default threshold stays 0.4, and "Adults" must mean exactly that, not a new number.
        assertEquals(OnlineClusterer.DEFAULT_SIMILARITY_THRESHOLD, GroupPreset.ADULTS.threshold!!, 1e-6f)
    }

    @Test
    fun matchingFindsANamedPresetOnlyAtItsExactThreshold() {
        assertEquals(GroupPreset.ADULTS, GroupPreset.matching(0.40f))
        assertEquals(GroupPreset.MIXED, GroupPreset.matching(0.50f))
        assertEquals(GroupPreset.CHILDREN, GroupPreset.matching(0.55f))
        assertEquals(GroupPreset.CUSTOM, GroupPreset.matching(0.45f))
        assertEquals(GroupPreset.CUSTOM, GroupPreset.matching(0.75f))
    }
}
