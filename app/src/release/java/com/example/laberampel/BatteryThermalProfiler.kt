package com.example.laberampel

import android.content.Context

/**
 * Release-build stub, deliberately living only under src/release (not src/main): the real
 * battery/thermal field-test logger at
 * app/src/debug/java/com/example/laberampel/BatteryThermalProfiler.kt declares the identical
 * class name/package, and a build-type source set (debug or release) is compiled together with
 * main but never with the other build type -- putting a same-named class in main as well as
 * here/debug would be a duplicate-class error, not an override. This way each variant sees
 * exactly one implementation: the real one for debug, this no-op for release, so the
 * polling/file-writing code is physically absent from a release APK's classes, not merely skipped
 * at runtime by a flag (DEVELOPMENT_PLAN.md: "a very clear off-switch to make sure it's not
 * compiled into the real app").
 */
class BatteryThermalProfiler(context: Context) {
    fun start() {}
    fun stop() {}
}
