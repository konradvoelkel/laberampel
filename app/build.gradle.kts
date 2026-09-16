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
        // The Play Store identity. Deliberately different from `namespace` (the Kotlin package,
        // still com.example.laberampel): Play Console refuses com.example.* IDs, and this one is
        // permanent from the first upload onward -- never change it again. Data directories and
        // the instrumented-test package (`<applicationId>.test`) follow this value, not namespace.
        applicationId = "de.konradvoelkel.laberampel"
        minSdk = 29
        targetSdk = 36
        // versionCode must strictly increase with every Play upload, even within closed testing.
        versionCode = 1
        versionName = "0.1.0"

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
        debug {
            // The real off-switch is structural, not this flag: BatteryThermalProfiler.kt has a
            // no-op stub under src/main and a real implementation under src/debug -- AGP's own
            // source-set selection means the polling code is physically absent from a release
            // build's compiled classes, not just skipped at runtime. This field is an explicit,
            // greppable marker of that intent, layered on top (DEVELOPMENT_PLAN.md).
            buildConfigField("boolean", "ENABLE_PROFILING", "true")
        }
        release {
            // R8 on (2026-09-15, DEVELOPMENT_PLAN.md §30.12): the two dex files were 12 MB of a
            // release APK, most of it library code the app never calls. The JNI surface that R8
            // must not touch is pinned in proguard-rules.pro; the release build is smoke-tested on
            // the emulator (model load + a full capture session) before it is trusted, since the
            // instrumented suite runs against debug and would not catch a stripped JNI class.
            isMinifyEnabled = true
            // Resource shrinking deliberately off: AGP cannot combine it with ABI splits and an
            // app bundle in one configuration (issuetracker.google.com/402800800), and this app's
            // resources are a few hundred kilobytes next to 50 MB of native libraries per ABI.
            isShrinkResources = false
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            if (hasReleaseSigningConfig) {
                signingConfig = signingConfigs.getByName("release")
            }
            buildConfigField("boolean", "ENABLE_PROFILING", "false")
        }
    }
    buildFeatures {
        buildConfig = true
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

    // Per-ABI APKs for the sideload path (DEVELOPMENT_PLAN.md §30.12). The universal APK carries
    // four ABIs' native libraries -- 177 MB of a 215 MB release build -- and a phone uses exactly
    // one of them. Play solves this with the App Bundle (§12); anyone installing an APK directly
    // (the owner, over wireless debugging; testers before Play) gets a slice a quarter the size
    // instead. The universal APK is still produced, as the fallback that runs anywhere.
    //
    // x86 (32-bit) is deliberately absent from the split list: no sherpa-onnx build is vendored
    // for it (app/THIRD_PARTY_PROVENANCE.md), so its only native content would be 33 MB of
    // onnxruntime serving VAD alone. It stays inside the universal APK, so nothing that worked
    // before stops working; it just does not get an APK of its own.
    splits {
        abi {
            isEnable = true
            reset()
            include("arm64-v8a", "armeabi-v7a", "x86_64")
            isUniversalApk = true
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
    // Off-the-shelf Material color-picker dialog for per-speaker color choice -- last released
    // 2021-12-03 (JitPack), so verified it actually resolves/builds under this project's current
    // AGP/Kotlin before relying on it (DEVELOPMENT_PLAN.md).
    implementation(libs.dhaval2404.colorpicker)
    testImplementation(libs.junit)
    testImplementation(libs.paparazzi)
    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(libs.androidx.espresso.core)
    androidTestImplementation(libs.androidx.espresso.accessibility)
    androidTestImplementation(libs.androidx.test.rules)
}