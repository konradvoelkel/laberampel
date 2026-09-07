package com.example.laberampel

import android.media.AudioRecord
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * DEVELOPMENT_PLAN.md §29.4 W4.2. Before this logic existed, a negative return from
 * `AudioRecord.read` fell straight through the capture loop's `if (readSize > 0)` guard, so a
 * broken microphone produced an infinitely fast, battery-burning loop that still reported
 * "Listening — silence" to the user. These cases pin down the judgement call in
 * [AudioCaptureService.shouldAbortCapture]: tolerate the transient, never spin on the permanent.
 */
class AudioCaptureServiceReadErrorTest {

    @Test
    fun aNormalReadNeverAborts() {
        assertFalse(AudioCaptureService.shouldAbortCapture(readSize = 512, consecutiveReadErrors = 0))
        // Even a zero-length read (legal, just means no data yet) is not an error.
        assertFalse(AudioCaptureService.shouldAbortCapture(readSize = 0, consecutiveReadErrors = 0))
    }

    @Test
    fun aDeadAudioRecordAbortsImmediately() {
        // ERROR_DEAD_OBJECT never recovers without rebuilding the AudioRecord, so retrying it is
        // pure waste -- it must not wait for the consecutive-error budget.
        assertTrue(
            AudioCaptureService.shouldAbortCapture(
                readSize = AudioRecord.ERROR_DEAD_OBJECT,
                consecutiveReadErrors = 1,
            ),
        )
    }

    @Test
    fun aTransientErrorIsToleratedButNotForever() {
        // A route change (headset plugged in, call ending) can produce a few bad reads; killing an
        // hour-long session over one of those would be worse than the bug this fixes.
        assertFalse(
            AudioCaptureService.shouldAbortCapture(
                readSize = AudioRecord.ERROR_INVALID_OPERATION,
                consecutiveReadErrors = 1,
                maxConsecutive = 25,
            ),
        )
        assertFalse(
            AudioCaptureService.shouldAbortCapture(
                readSize = AudioRecord.ERROR_INVALID_OPERATION,
                consecutiveReadErrors = 24,
                maxConsecutive = 25,
            ),
        )
        assertTrue(
            AudioCaptureService.shouldAbortCapture(
                readSize = AudioRecord.ERROR_INVALID_OPERATION,
                consecutiveReadErrors = 25,
                maxConsecutive = 25,
            ),
        )
    }
}
