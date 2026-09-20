package com.example.laberampel

import android.content.pm.PackageManager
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
}
