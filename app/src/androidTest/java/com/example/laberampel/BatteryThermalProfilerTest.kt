package com.example.laberampel

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * Real-device coverage for the debug build's [BatteryThermalProfiler] (DEVELOPMENT_PLAN.md §20):
 * this class only exists in the `debug` source set (a separate no-op stub ships in `release`, see
 * that file's own doc comment), so this test -- like every androidTest -- only ever runs against
 * the debug variant, which is exactly the variant that has real logging behavior to verify.
 *
 * Doesn't wait for a real poll interval (5s) to elapse to keep this fast -- [start]/[stop] in
 * quick succession is enough to prove the file gets created with a header row under the right
 * (non-backed-up) directory, which is the property worth a real device for; the poll loop itself
 * is a plain `Handler.postDelayed`, not meaningfully different to test than any other timer.
 */
@RunWith(AndroidJUnit4::class)
class BatteryThermalProfilerTest {

    @Test
    fun startThenStopWritesACsvFileWithAHeaderUnderNoBackupFilesDir() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val profilingDir = File(context.noBackupFilesDir, "profiling")
        val before = profilingDir.listFiles()?.map { it.name }?.toSet() ?: emptySet()

        val profiler = BatteryThermalProfiler(context)
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            profiler.start()
            profiler.stop()
        }

        val after = profilingDir.listFiles()?.map { it.name }?.toSet() ?: emptySet()
        val newFiles = after - before
        assertTrue("expected a new profiling CSV file under noBackupFilesDir/profiling", newFiles.isNotEmpty())

        val csvFile = profilingDir.listFiles()!!.first { it.name in newFiles }
        val firstLine = csvFile.bufferedReader().use { it.readLine() }
        assertTrue(
            "expected the CSV header row, got: $firstLine",
            firstLine == "timestampMs,batteryPct,tempC,thermalStatus",
        )

        csvFile.delete() // leave no test residue behind, same posture as SpeakerProfileStoreTest's tearDown
    }
}
