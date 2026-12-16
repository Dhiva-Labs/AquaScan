plugins {
    kotlin("multiplatform") version "2.5.0" apply false
    id("org.jetbrains.kotlin.plugin.compose") version "2.5.0" apply false
    // The Android Gradle plugin is declared in androidApp/build.gradle.kts, so
    // machines without Google's Maven repository can still build `shared`.
}
