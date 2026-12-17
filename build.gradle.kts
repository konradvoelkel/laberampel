// Top-level build file where you can add configuration options common to all sub-projects/modules.

// AGP 9+ has built-in Kotlin support -- the separate org.jetbrains.kotlin.android plugin is no
// longer applied (see app/build.gradle.kts). Built-in Kotlin defaults to KGP 2.2.10; pin to the
// newer version tracked in gradle/libs.versions.toml's "kotlin" entry instead, which stays the
// single source of truth for the Kotlin version even though the plugin itself is gone.
buildscript {
    repositories {
        google()
        mavenCentral()
    }
    dependencies {
        classpath("org.jetbrains.kotlin:kotlin-gradle-plugin:${libs.versions.kotlin.get()}")
    }
}

plugins {
    alias(libs.plugins.androidApplication) apply false
    // Resolved here so :app can apply it by alias (DEVELOPMENT_PLAN.md §46).
    alias(libs.plugins.composeCompiler) apply false
}
