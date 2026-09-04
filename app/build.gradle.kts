import java.util.Properties

plugins {
    alias(libs.plugins.androidApplication)
    // JVM-only screenshot testing (§10.1's "Paparazzi screenshot matrix" item) -- renders layouts
    // via layoutlib without an emulator/device. 2.0.0-alpha05+ specifically: alpha04 and lower are
    // not compatible with Gradle 9 (which AGP 9 requires) -- see
    // https://developer.android.com/agents/skills/build-system/agp/agp-9-upgrade/references/paparazzi-gradle-9
    alias(libs.plugins.paparazzi)
}

// Release signing (Phase 5, DEVELOPMENT_PLAN.md §4): read from a local, gitignored
// keystore.properties if present -- see keystore.properties.example for the expected format and
// how to generate one. Deliberately not generated/committed here; falls back to an unsigned
// release build (fine for local `assembleRelease` testing, not distributable) until it exists.
val keystorePropertiesFile = rootProject.file("app/keystore.properties")
val keystoreProperties = Properties().apply {
    if (keystorePropertiesFile.exists()) {
        keystorePropertiesFile.inputStream().use { load(it) }
    }
}
val hasReleaseSigningConfig = keystorePropertiesFile.exists()

android {
    namespace = "com.example.laberampel"
    compileSdk = 37

    defaultConfig {
        applicationId = "com.example.laberampel"
        minSdk = 29
        targetSdk = 36
        versionCode = 1
        versionName = "1.0"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    signingConfigs {
        if (hasReleaseSigningConfig) {
            create("release") {
                storeFile = file(keystoreProperties.getProperty("storeFile"))
                storePassword = keystoreProperties.getProperty("storePassword")
                keyAlias = keystoreProperties.getProperty("keyAlias")
                keyPassword = keystoreProperties.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            if (hasReleaseSigningConfig) {
                signingConfig = signingConfigs.getByName("release")
            }
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }
    // No explicit kotlinOptions{}/kotlin{} block needed: with AGP 9's built-in Kotlin support,
    // kotlin.compilerOptions.jvmTarget defaults to compileOptions.targetCompatibility above.

    // 16KB page-size compatibility (Play Store requirement as of late 2025 for new
    // submissions/updates -- surfaced concretely on-device 2026-09-04 via a real
    // "Android App Compatibility" warning on the physical Pixel 10 Pro naming exactly the
    // vendored libsherpa-onnx-jni.so/libonnxruntime.so/libonnxruntime4j_jni.so as non-compliant).
    // This flag makes AGP's own packaging 16KB-aligned; it does NOT fix the vendored prebuilt
    // .so files themselves, which were compiled by upstream (onnxruntime-android, sherpa-onnx)
    // with an older NDK -- that needs new upstream releases or a local rebuild, tracked as its
    // own open item, not resolved by this version bump. See DEVELOPMENT_PLAN.md §12.
    packaging {
        jniLibs {
            useLegacyPackaging = false
        }
    }
}

dependencies {

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.appcompat)
    implementation(libs.material)
    implementation(libs.androidx.activity)
    implementation(libs.androidx.constraintlayout)
    implementation(libs.androidx.coordinatorlayout)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.android.vad.silero)
    // Explicit override, not just a transitive pin: android-vad:silero:2.0.6 depends on
    // onnxruntime-android:1.16.3 (March 2024), whose native libs are 4KB-page-aligned only --
    // confirmed via readelf, and the concrete cause of the real on-device 16KB-page-size
    // compatibility warning found 2026-09-04 (DEVELOPMENT_PLAN.md §13). Gradle resolves
    // conflicting versions of the same dependency to the highest requested one, so this bumps it
    // app-wide. Pinned to 1.28.0 specifically, not the newer 1.29.0: both are 16KB-aligned
    // (confirmed via readelf), but 1.29.0 bundles a Microsoft telemetry SDK that writes a file to
    // the cache dir on init -- a real PrivacyStorageAuditTest-caught regression 1.28.0 doesn't
    // have. See §13 before bumping this further.
    implementation(libs.onnxruntime.android)
    // Remembered-speaker profiles (DEVELOPMENT_PLAN.md §11.2): Keystore-backed AES256-GCM
    // encryption for the one on-device file that's allowed to outlive a session.
    implementation(libs.androidx.security.crypto)
    testImplementation(libs.junit)
    testImplementation(libs.paparazzi)
    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(libs.androidx.espresso.core)
    androidTestImplementation(libs.androidx.espresso.accessibility)
    androidTestImplementation(libs.androidx.test.rules)
}