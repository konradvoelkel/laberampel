pluginManagement {
    repositories {
        google {
            content {
                includeGroupByRegex("com\\.android.*")
                includeGroupByRegex("com\\.google.*")
                includeGroupByRegex("androidx.*")
            }
        }
        mavenCentral()
        gradlePluginPortal()
    }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
        // JitPack: source for com.github.gkonovalov.android-vad (Silero VAD), see
        // DEVELOPMENT_PLAN.md §4 Phase 1 / §7 for why this specific dependency was chosen.
        maven { url = uri("https://jitpack.io") }
    }
}

rootProject.name = "Laberampel"
include(":app")
