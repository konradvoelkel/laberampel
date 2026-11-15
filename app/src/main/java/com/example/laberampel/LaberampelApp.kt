package com.example.laberampel

import android.app.Application
import android.content.Context
import android.system.Os

/**
 * Exists for one line (DEVELOPMENT_PLAN.md §58): onnxruntime's Android builds carry a telemetry
 * SDK since 1.29.0, and the switch its own documentation calls complete is an environment
 * variable that has to be set before the runtime initialises. `attachBaseContext` is the earliest
 * code of the app's own that runs in the process -- before any ContentProvider, so also before a
 * library's auto-start provider, and long before `VadSilero` creates the `OrtEnvironment`.
 *
 * This is the second lock, not the first. The first is in AndroidManifest.xml, which removes
 * onnxruntime's telemetry provider and both permissions it asks for at build time.
 */
class LaberampelApp : Application() {
    override fun attachBaseContext(base: Context) {
        Os.setenv(ORT_DISABLE_TELEMETRY, "1", true)
        super.attachBaseContext(base)
    }

    companion object {
        const val ORT_DISABLE_TELEMETRY = "ORT_DISABLE_TELEMETRY"
    }
}
