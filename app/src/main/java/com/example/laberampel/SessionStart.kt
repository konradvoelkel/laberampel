package com.example.laberampel

import android.content.Context
import android.content.Intent
import com.konovalov.vad.silero.config.Mode

/**
 * Everything a session starts with (DEVELOPMENT_PLAN.md §49): what the setup screen chose and
 * what the settings say, as plain values, so the ViewModel can be asked for it on the JVM and
 * [toIntent] turns it into the service's Intent on the device. The enrolment seeds (§34.4) ride
 * along in that in-process Intent and are never written anywhere.
 */
data class SessionStart(
    val expectedSpeakers: Int,
    val vadMode: Mode,
    val clusteringThreshold: Float,
    val mode: SessionMode,
    val tooLoudLineDb: Float,
    val chimeAboveLine: Boolean,
    val enrolmentSeeds: List<FloatArray>,
) {
    companion object {
        // The count chips run from two: one person is not a conversation. The upper bound is the
        // absolute tracking limit, referenced rather than duplicated so the two can't drift.
        const val MIN_SPEAKER_COUNT = 2
        val MAX_SPEAKER_COUNT = OnlineClusterer.DEFAULT_HARD_MAX_SPEAKERS
    }
}

fun SessionStart.toIntent(context: Context): Intent {
    val intent = Intent(context, AudioCaptureService::class.java)
        .putExtra(AudioCaptureService.EXTRA_EXPECTED_SPEAKERS, expectedSpeakers)
        .putExtra(AudioCaptureService.EXTRA_VAD_MODE, vadMode.name)
        .putExtra(AudioCaptureService.EXTRA_CLUSTERING_THRESHOLD, clusteringThreshold)
        .putExtra(AudioCaptureService.EXTRA_SESSION_MODE, mode.name)
        .putExtra(AudioCaptureService.EXTRA_TOO_LOUD_LINE_DB, tooLoudLineDb)
        .putExtra(AudioCaptureService.EXTRA_CHIME_ABOVE_LINE, chimeAboveLine)
    if (enrolmentSeeds.isNotEmpty()) {
        intent.putExtra(AudioCaptureService.EXTRA_ENROLMENT_SEEDS, AudioCaptureService.packEnrolmentSeeds(enrolmentSeeds))
        intent.putExtra(AudioCaptureService.EXTRA_ENROLMENT_DIM, enrolmentSeeds.first().size)
    }
    return intent
}
