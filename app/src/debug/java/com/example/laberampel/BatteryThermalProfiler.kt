package com.example.laberampel

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import java.io.File
import java.io.FileWriter

/**
 * Debug-build-only battery/thermal field-test logger (DEVELOPMENT_PLAN.md). This file is compiled
 * only into debug builds -- see the release stub at
 * app/src/main/java/com/example/laberampel/BatteryThermalProfiler.kt for why that's a structural
 * guarantee, not just a runtime check.
 *
 * Not audio-derived, so this doesn't touch the privacy guarantee PrivacyStorageAuditTest verifies
 * -- but still opt-in per session (AppSettings.profilingEnabled, checked by the caller) and still
 * written to [Context.getNoBackupFilesDir] (same precedent as SpeakerProfileStore), so a field
 * test's log doesn't linger in a backup/sync path either. Unencrypted: this is battery percentage
 * and thermal status, not a voice biometric.
 */
class BatteryThermalProfiler(private val context: Context) {

    private val handler = Handler(Looper.getMainLooper())
    private var writer: FileWriter? = null
    private var startTimeMs = 0L

    private val pollRunnable = object : Runnable {
        override fun run() {
            poll()
            handler.postDelayed(this, POLL_INTERVAL_MS)
        }
    }

    fun start() {
        startTimeMs = System.currentTimeMillis()
        val dir = File(context.noBackupFilesDir, "profiling").apply { mkdirs() }
        val file = File(dir, "session-$startTimeMs.csv")
        writer = FileWriter(file, true).apply {
            write("timestampMs,batteryPct,tempC,thermalStatus\n")
        }
        handler.post(pollRunnable)
    }

    fun stop() {
        handler.removeCallbacks(pollRunnable)
        writer?.close()
        writer = null
    }

    private fun poll() {
        val batteryIntent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = batteryIntent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = batteryIntent?.getIntExtra(BatteryManager.EXTRA_SCALE, -1) ?: -1
        val batteryPct = if (level >= 0 && scale > 0) level * 100 / scale else -1
        val tempTenthsC = batteryIntent?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, -1) ?: -1
        val tempC = if (tempTenthsC >= 0) tempTenthsC / 10f else -1f

        val powerManager = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
        val thermalStatus = powerManager?.currentThermalStatus ?: -1

        writer?.write("${System.currentTimeMillis()},$batteryPct,$tempC,$thermalStatus\n")
        writer?.flush()
    }

    companion object {
        private const val POLL_INTERVAL_MS = 5_000L
    }
}
