// Plugins go on the root build script classpath so Kotlin and the Android
// Gradle plugin share one class loader (required by AGP's built-in Kotlin).
// The Android plugin is only added where an Android SDK is installed, so the
// shared module and its tests still build on machines without one.
buildscript {
    val hasAndroidSdk = System.getenv("ANDROID_HOME") != null || System.getenv("ANDROID_SDK_ROOT") != null ||
        file("local.properties").let { it.exists() && it.readText().contains("sdk.dir") }
    repositories {
        if (hasAndroidSdk) google()
        gradlePluginPortal()
        mavenCentral()
    }
    dependencies {
        classpath("org.jetbrains.kotlin:kotlin-gradle-plugin:2.5.0")
        classpath("org.jetbrains.kotlin:compose-compiler-gradle-plugin:2.5.0")
        if (hasAndroidSdk) classpath("com.android.tools.build:gradle:9.5.3")
    }
}
