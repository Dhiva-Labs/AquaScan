import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "com.dhivalabs.aquascan"
    compileSdk {
        version = release(37) { minorApiLevel = 1 }
    }
    ndkVersion = "27.3.13750724"

    defaultConfig {
        applicationId = "com.dhivalabs.aquascan"
        minSdk = 26
        targetSdk = 36
        versionCode = 1
        versionName = "0.1.0"

        externalNativeBuild {
            cmake {
                arguments += listOf(
                    "-DAQ_BUILD_JNI=ON",
                    "-DAQ_BUILD_TESTS=OFF",
                    "-DAQ_BUILD_TOOLS=OFF",
                    "-DANDROID_STL=c++_static",
                )
            }
        }
        ndk {
            abiFilters += listOf("arm64-v8a", "armeabi-v7a", "x86_64")
        }
    }

    externalNativeBuild {
        cmake {
            path = file("../core/CMakeLists.txt")
            version = "3.31.5"
        }
    }

    // Test builds are signed with a key kept in the repo, so each new APK
    // installs over the previous one instead of being refused as a conflict.
    // It is a debug key only; store builds are signed separately.
    signingConfigs {
        getByName("debug") {
            storeFile = file("debug.keystore")
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
    }

    buildTypes {
        debug {
            applicationIdSuffix = ".debug"
            // The commit is shown on the Documents screen, to tell test builds apart.
            val commit = System.getenv("GITHUB_SHA")?.take(7)
                ?: runCatching {
                    providers.exec { commandLine("git", "rev-parse", "--short=7", "HEAD") }.standardOutput.asText.get().trim()
                }.getOrNull()
            versionNameSuffix = "-debug" + (commit?.takeIf { it.isNotEmpty() }?.let { "-$it" } ?: "")
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
    }

    // OCR models are already dense; storing them uncompressed avoids
    // inflating them on every load.
    androidResources {
        noCompress += "onnx"
    }

    // Reproducible builds for F-Droid: no build-time metadata in the APK.
    dependenciesInfo {
        includeInApk = false
        includeInBundle = false
    }
}

kotlin {
    compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }
}

dependencies {
    implementation(project(":shared"))

    implementation(platform("androidx.compose:compose-bom:2026.12.00"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.activity:activity-compose:1.13.0")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.11.1")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.11.1")
    implementation("androidx.core:core-ktx:1.19.1")
    implementation("androidx.exifinterface:exifinterface:1.4.2")

    // On-device OCR (PaddleOCR models, see scripts/fetch-ocr-models.py).
    implementation("com.microsoft.onnxruntime:onnxruntime-android:1.32.0")

    val camerax = "1.7.0"
    implementation("androidx.camera:camera-core:$camerax")
    implementation("androidx.camera:camera-camera2:$camerax")
    implementation("androidx.camera:camera-lifecycle:$camerax")
    implementation("androidx.camera:camera-view:$camerax")
}
