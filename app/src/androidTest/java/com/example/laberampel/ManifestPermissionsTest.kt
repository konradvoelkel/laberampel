package com.example.laberampel

import android.content.pm.PackageManager
import android.system.Os
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The installed APK's permission set, read back from the platform itself
 * (DEVELOPMENT_PLAN.md §31, 2026-09-19). The build-time `verify<Variant>ManifestPermissions` task
 * checks what AGP merged; this checks what Android actually installed, which is the only thing
 * that matters for the promise in `PRIVACY_POLICY.md`: "Laberampel has no permission to access the
 * internet at all". Exact equality with the same allowlist, for the same reason the Gradle task
 * uses one: an unexpected permission of any kind is a bug, and INTERNET is the one that would
 * turn the privacy policy into a false statement.
 */
@RunWith(AndroidJUnit4::class)
class ManifestPermissionsTest {

    @Test
    fun installedApkRequestsExactlyTheExpectedPermissions() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val info = context.packageManager.getPackageInfo(context.packageName, PackageManager.GET_PERMISSIONS)
        val requested = info.requestedPermissions?.toSet().orEmpty()

        val expected = setOf(
            "android.permission.RECORD_AUDIO",
            "android.permission.FOREGROUND_SERVICE",
            "android.permission.FOREGROUND_SERVICE_MICROPHONE",
            "android.permission.POST_NOTIFICATIONS",
            "${context.packageName}.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION",
        )
        assertEquals(
            "installed permissions drifted from the allowlist -- unexpected: ${requested - expected}, " +
                "missing: ${expected - requested}",
            expected,
            requested,
        )
    }

    /**
     * The installed APK's ContentProviders (DEVELOPMENT_PLAN.md §58). A provider is code that runs
     * at process start, before anything of the app's own; onnxruntime-android starts its
     * telemetry SDK from one since 1.29.0, and AndroidManifest.xml removes it. Exact equality, as
     * above: the one provider left is androidx.startup's.
     */
    @Test
    fun installedApkDeclaresExactlyTheExpectedProviders() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val info = context.packageManager.getPackageInfo(context.packageName, PackageManager.GET_PROVIDERS)
        val declared = info.providers?.map { it.name }?.toSet().orEmpty()

        val expected = setOf("androidx.startup.InitializationProvider")
        assertEquals(
            "installed ContentProviders drifted from the allowlist -- unexpected: ${declared - expected}, " +
                "missing: ${expected - declared}",
            expected,
            declared,
        )
    }

    /**
     * The second lock (§58): onnxruntime reads this variable when it initialises, and with it set
     * creates neither uploader nor events nor device identifier. [LaberampelApp] sets it in
     * `attachBaseContext`; this test runs in the app's process and reads it back, so removing the
     * `android:name` from the manifest, or the line from the class, turns it red.
     */
    @Test
    fun onnxruntimeTelemetrySwitchIsSetInTheAppProcess() {
        assertEquals("1", Os.getenv(LaberampelApp.ORT_DISABLE_TELEMETRY))
    }
}
