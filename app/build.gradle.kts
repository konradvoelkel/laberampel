import com.android.build.api.artifact.SingleArtifact
import java.util.Properties

plugins {
    alias(libs.plugins.androidApplication)
    // JVM-only screenshot testing (§10.1's "Paparazzi screenshot matrix" item) -- renders layouts
    // via layoutlib without an emulator/device. 2.0.0-alpha05+ specifically: alpha04 and lower are
    // not compatible with Gradle 9 (which AGP 9 requires) -- see
    // https://developer.android.com/agents/skills/build-system/agp/agp-9-upgrade/references/paparazzi-gradle-9
    alias(libs.plugins.paparazzi)
    // Jetpack Compose (DEVELOPMENT_PLAN.md §46, decision 21). The Compose compiler is a Kotlin
    // compiler plugin and must match the Kotlin version exactly -- hence version.ref = "kotlin" in
    // the catalog, the same entry the buildscript classpath pins built-in Kotlin to.
    alias(libs.plugins.composeCompiler)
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
    // 37.1, not 37: Compose 1.13 (BOM 2026.12.00) requires it (§68, §69). targetSdk stays 37.
    compileSdk {
        version = release(37) { minorApiLevel = 1 }
    }

    defaultConfig {
        // The Play Store identity. Deliberately different from `namespace` (the Kotlin package,
        // still com.example.laberampel): Play Console refuses com.example.* IDs, and this one is
        // permanent from the first upload onward -- never change it again. Data directories and
        // the instrumented-test package (`<applicationId>.test`) follow this value, not namespace.
        applicationId = "de.konradvoelkel.laberampel"
        minSdk = 29
        // 37 = Android 17 since 2026-10-07 (§48). Its targeting changes were read against this
        // app: the one about audio in the background asks for a while-in-use foreground service,
        // which the microphone-typed AudioCaptureService already is; nothing else applies.
        targetSdk = 37
        // versionCode must strictly increase with every Play upload, even within closed testing.
        // 1 = v0.1.0-alpha, a published GitHub release. 2 = the 0.1.0 APKs that went onto
        // laberampel.de/download/ on 2026-09-20 -- published, so 2 is spent even though no Play
        // upload has happened. 3 since 2026-09-24: the brand went magenta (§38) and the download
        // page must not serve different bytes under a version number people have already
        // checksummed (§38.5). verifyVersionCodeBumped refuses a release build whose versionCode
        // is not above the last v* tag's -- so after tagging v0.1.1 a release build needs 4.
        // 4 = the 0.1.2 APKs on laberampel.de/download/ since 2026-09-27, tagged v0.1.2: the
        // §41 rotation and settings-dialog fixes. 5 = the 0.1.3 APKs since 2026-09-29, tagged
        // v0.1.3: §43, the link to the site. 6 = the 0.1.4 APKs since 2026-10-08, tagged v0.1.4:
        // the Compose UI (§52.2). 7 = the 0.1.5 APKs since 2026-11-16, tagged v0.1.5: onnxruntime
        // 1.32.0 with its telemetry off, sherpa-onnx 2.0.1 (§61.4). 8 since then, by the same rule
        // each of those was set under: the working version, nothing published at it, and the
        // versionName moves with it because 0.1.5 now names bytes people can checksum (§38.5).
        // 9 / 0.1.7 since 2026-12-17: the tree at the moment the repository went public, tagged
        // v0.1.7 (§79); 8 / 0.1.6 was never published, so no APK carries that name. 10 / 0.1.8
        // since the same day: the tag v0.1.7 (code 9) made a release build at 9 impossible, so the
        // first build published after the repository went public is 0.1.8 (§80).
        versionCode = 10
        versionName = "0.1.8"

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
        compose = true
    }
    sourceSets {
        // Fakes shared by the JVM and the instrumented tests (DEVELOPMENT_PLAN.md §49): the fake
        // Settings, ProfileStore, Strings, SavedValues and recorder, and the scenario model that
        // Paparazzi and the Compose UI suites both render.
        // `kotlin`, not `java`: under AGP 9's built-in Kotlin only the Kotlin source directory set
        // reaches kotlinc (a `java.srcDir` with .kt files in it compiles nothing, silently).
        // `directories`, not `srcDir(Any)`: the latter is deprecated in AGP 9.5 (§54).
        getByName("test").kotlin.directories.add("src/sharedTest/kotlin")
        getByName("androidTest").kotlin.directories.add("src/sharedTest/kotlin")
    }
    lint {
        // Lint gates CI since §48, and a new warning fails the build instead of accumulating:
        // the tree was at 0 errors / 0 warnings when this was switched on. Disabled, with reasons:
        // NotShrinkingResources is deliberate (§30.12, resource shrinking cannot combine with ABI
        // splits and a bundle); the three version-currency checks would fail every build the day
        // any dependency publishes a release, which is a thing to read in §47-style surveys, not a
        // build error.
        warningsAsErrors = true
        abortOnError = true
        disable += listOf("NotShrinkingResources", "NewerVersionAvailable", "GradleDependency", "AndroidGradlePluginVersion")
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

// --- Permission allowlist, checked on every build (DEVELOPMENT_PLAN.md §31, 2026-09-19) ---
// "No INTERNET permission" is the load-bearing half of the privacy promise, and it is a property
// of the *merged* manifest: any dependency (a color picker from JitPack, a future billing library)
// can add a <uses-permission> through manifest merging with no change to this repo's own manifest.
// AndroidManifest.xml carries a tools:node="remove" for INTERNET; this task is the second lock --
// it reads the manifest AGP actually merged for each variant and fails the build if the set of
// requested permissions is anything other than exactly the list below. Exact equality, not a
// blocklist: a new permission nobody meant to add (network state, storage, ...) is a bug too, and
// a permission that vanished means the list here has drifted from reality.
val expectedManifestPermissions = listOf(
    "android.permission.RECORD_AUDIO",
    "android.permission.FOREGROUND_SERVICE",
    "android.permission.FOREGROUND_SERVICE_MICROPHONE",
    "android.permission.POST_NOTIFICATIONS",
    // Declared by androidx.core for its own not-exported dynamic receivers; signature-protected,
    // app-private, and not a capability of any kind.
    "de.konradvoelkel.laberampel.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION",
)

// The same lock for ContentProviders (DEVELOPMENT_PLAN.md §58, 2026-11-15). A provider is code a
// dependency gets to run at process start, before anything of the app's own: onnxruntime-android
// starts its telemetry SDK from one since 1.29.0. AndroidManifest.xml removes that provider; this
// list is what makes the removal a fact about the build instead of a line somebody can delete --
// and it catches the next library that brings a provider of its own.
val expectedManifestProviders = listOf(
    // androidx.startup: runs the initializers of lifecycle-process and profileinstaller.
    "androidx.startup.InitializationProvider",
)

abstract class VerifyManifestPermissionsTask : DefaultTask() {
    @get:InputFile
    abstract val mergedManifest: RegularFileProperty

    @get:Input
    abstract val allowedPermissions: ListProperty<String>

    @get:Input
    abstract val allowedProviders: ListProperty<String>

    @TaskAction
    fun verify() {
        val manifest = mergedManifest.get().asFile
        val found = Regex("""<uses-permission[^>]*android:name="([^"]+)"""")
            .findAll(manifest.readText())
            .map { it.groupValues[1] }
            .toSet()
        val allowed = allowedPermissions.get().toSet()
        val unexpected = found - allowed
        val missing = allowed - found
        if (unexpected.isNotEmpty() || missing.isNotEmpty()) {
            throw GradleException(
                "Merged manifest permissions differ from the allowlist in app/build.gradle.kts " +
                    "(${manifest.path}).\n" +
                    "  unexpected: $unexpected\n" +
                    "  missing:    $missing\n" +
                    "If a dependency added a permission, that is exactly what this check exists " +
                    "to catch -- see DEVELOPMENT_PLAN.md §31 before changing the list.",
            )
        }
        logger.lifecycle("Manifest permissions OK: ${found.sorted()}")

        val providers = Regex("""<provider[^>]*android:name="([^"]+)"""")
            .findAll(manifest.readText())
            .map { it.groupValues[1] }
            .toSet()
        val allowedProviderSet = allowedProviders.get().toSet()
        if (providers != allowedProviderSet) {
            throw GradleException(
                "Merged manifest ContentProviders differ from the allowlist in app/build.gradle.kts " +
                    "(${manifest.path}).\n" +
                    "  unexpected: ${providers - allowedProviderSet}\n" +
                    "  missing:    ${allowedProviderSet - providers}\n" +
                    "A provider runs at process start, before any code of this app; a dependency " +
                    "that adds one is what this check exists to catch -- see DEVELOPMENT_PLAN.md §58.",
            )
        }
        logger.lifecycle("Manifest providers OK: ${providers.sorted()}")
    }
}

// --- versionCode must go up with every release (DEVELOPMENT_PLAN.md §32, 2026-09-20) ---
// Play rejects an upload whose versionCode is not above every previous upload, and it does so at
// review time, silently, after the AAB is built and the tester list is waiting. The convention
// this enforces: every published build is tagged `v*`, and a release build must carry a
// versionCode strictly greater than the one recorded at the newest such tag. Skipped (with a
// note) when there is no git history or no tag -- a CI shallow checkout, a fresh clone.
val lastReleaseTag: Provider<String> = providers.exec {
    commandLine("git", "describe", "--tags", "--abbrev=0", "--match", "v*")
    isIgnoreExitValue = true
}.standardOutput.asText.map { it.trim() }

val versionCodeAtLastReleaseTag: Provider<Int> = lastReleaseTag.flatMap { tag ->
    if (tag.isEmpty()) {
        providers.provider { -1 }
    } else {
        providers.exec {
            commandLine("git", "show", "$tag:app/build.gradle.kts")
            isIgnoreExitValue = true
        }.standardOutput.asText.map { text ->
            Regex("""versionCode\s*=\s*(\d+)""").find(text)?.groupValues?.get(1)?.toInt() ?: -1
        }
    }
}

abstract class VerifyVersionCodeBumpedTask : DefaultTask() {
    @get:Input
    abstract val currentVersionCode: Property<Int>

    @get:Input
    abstract val lastTag: Property<String>

    @get:Input
    abstract val taggedVersionCode: Property<Int>

    @TaskAction
    fun verify() {
        val tag = lastTag.get()
        val tagged = taggedVersionCode.get()
        if (tag.isEmpty() || tagged < 0) {
            logger.lifecycle("versionCode check skipped: no v* tag reachable from this checkout")
            return
        }
        val current = currentVersionCode.get()
        if (current <= tagged) {
            throw GradleException(
                "versionCode is $current but the last release tag ($tag) already shipped $tagged. " +
                    "Bump versionCode in app/build.gradle.kts before building a release " +
                    "(DEVELOPMENT_PLAN.md §32).",
            )
        }
        logger.lifecycle("versionCode OK: $current > $tagged at $tag")
    }
}

val verifyVersionCodeBumped = tasks.register<VerifyVersionCodeBumpedTask>("verifyVersionCodeBumped") {
    group = "verification"
    description = "Fails a release build whose versionCode is not above the last v* tag's."
    currentVersionCode.set(android.defaultConfig.versionCode ?: 0)
    lastTag.set(lastReleaseTag)
    taggedVersionCode.set(versionCodeAtLastReleaseTag)
}

androidComponents {
    onVariants { variant ->
        if (variant.buildType == "release") {
            tasks.matching { it.name == "assembleRelease" || it.name == "bundleRelease" }
                .configureEach { dependsOn(verifyVersionCodeBumped) }
        }
        val variantName = variant.name.replaceFirstChar { it.uppercase() }
        val verify = tasks.register<VerifyManifestPermissionsTask>("verify${variantName}ManifestPermissions") {
            group = "verification"
            description = "Fails if the merged $variantName manifest requests a permission or declares a ContentProvider outside the allowlists."
            mergedManifest.set(variant.artifacts.get(SingleArtifact.MERGED_MANIFEST))
            allowedPermissions.set(expectedManifestPermissions)
            allowedProviders.set(expectedManifestProviders)
        }
        // Every path that produces an installable: APK (assemble), AAB (bundle), and `check`.
        tasks.matching { it.name == "assemble$variantName" || it.name == "bundle$variantName" || it.name == "check" }
            .configureEach { dependsOn(verify) }
    }
}

// The locale parity test (StringResourceParityTest, §51) reads src/main/res straight off disk,
// which Gradle's up-to-date check cannot see on its own (playbook §3.7): declared as an input, so
// an edited string re-runs the unit tests instead of reporting a stale pass.
tasks.withType<Test>().configureEach {
    inputs.dir(layout.projectDirectory.dir("src/main/res"))
}

dependencies {

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    // Jetpack Compose (DEVELOPMENT_PLAN.md §46): the BOM fixes every androidx.compose.* version in
    // one place, for the app and for the instrumented tests alike.
    implementation(platform(libs.compose.bom))
    androidTestImplementation(platform(libs.compose.bom))
    implementation(libs.compose.material3)
    implementation(libs.compose.foundation)
    implementation(libs.compose.ui)
    implementation(libs.compose.ui.graphics)
    implementation(libs.compose.ui.tooling.preview)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    debugImplementation(libs.compose.ui.tooling)
    debugImplementation(libs.compose.ui.test.manifest)
    androidTestImplementation(libs.compose.ui.test.junit4)
    androidTestImplementation(libs.compose.ui.test.junit4.accessibility)
    implementation(libs.android.vad.silero)
    // Explicit override, not just a transitive pin: android-vad:silero asks for an older
    // onnxruntime-android than the app may ship. Under 2.0.6 that was 1.16.3 (March 2024), whose
    // native libs are 4KB-page-aligned only -- confirmed via readelf, and the concrete cause of
    // the real on-device 16KB-page-size compatibility warning found 2026-09-04
    // (DEVELOPMENT_PLAN.md §13); the 2.0.10 resolved since §48 asks for 1.22.0. Gradle resolves
    // conflicting versions of the same dependency to the highest requested one, so this bumps it
    // app-wide. 1.32.0 since DEVELOPMENT_PLAN.md §59 (2026-11-15); 1.28.0 before, for two months.
    // From 1.29.0 on the AAR carries Microsoft's telemetry SDK, on by default, and 1.29.0 wrote a
    // file into the cache dir on init, which PrivacyStorageAuditTest caught (§13). It is switched
    // off twice here (§58): AndroidManifest.xml removes the ContentProvider the SDK starts from
    // and the two permissions the AAR asks for, held by the allowlists above, and LaberampelApp
    // sets ORT_DISABLE_TELEMETRY before any other code of the process runs. Before bumping this
    // further: CLAUDE.md lists the checks, and the audit has to pass alone on a fresh install.
    implementation(libs.onnxruntime.android)
    // Remembered-speaker profiles (DEVELOPMENT_PLAN.md §11.2) are encrypted by the platform's own
    // Keystore and Cipher since §50; Jetpack Security (androidx.security:security-crypto), which
    // wrapped them until then, is deprecated with no successor and left with Tink in its wake.
    // The per-speaker colour picker is in-house since DEVELOPMENT_PLAN.md §34.7 (decision 18):
    // SpeakerColorPicker, twelve fixed swatches. The 2021 JitPack ColorPicker library it replaced
    // is gone from here and from open_source_notices.txt; the JitPack repository itself stays in
    // settings.gradle.kts because android-vad comes from there.
    // AppCompat, Material Components for Android, ConstraintLayout and CoordinatorLayout left with
    // the View toolkit (§46, decision 21): Compose paints every pixel, so no View-based library
    // remains in the app's own dependency list.
    testImplementation(libs.junit)
    testImplementation(libs.paparazzi)
    androidTestImplementation(libs.androidx.junit)
    // Espresso stays only as what the Compose test rule and its accessibility checks build on:
    // enableAccessibilityChecks() runs the same Accessibility Test Framework, pulled in through
    // espresso-accessibility.
    androidTestImplementation(libs.androidx.espresso.core)
    androidTestImplementation(libs.androidx.espresso.accessibility)
    androidTestImplementation(libs.androidx.test.rules)
}
