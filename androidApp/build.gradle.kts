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
                    // Phones with 16 KB memory pages (required by Google Play).
                    "-DANDROID_SUPPORT_FLEXIBLE_PAGE_SIZES=ON",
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

    // Two builds of the same app:
    //  - offline: no INTERNET permission at all (F-Droid, and the default).
    //  - cloud:   adds optional upload to the user's own Google Drive.
    // The Google OAuth client ("Desktop app" type, like CloudDrop's) comes from
    // oauth-client.env (scripts/set-oauth-client.sh), the AQUASCAN_GOOGLE_CLIENT_ID/
    // SECRET environment variables or Gradle properties at build time; without
    // one, users can enter their own in the app.
    flavorDimensions += "network"
    productFlavors {
        create("offline") {
            dimension = "network"
            isDefault = true
        }
        create("cloud") {
            dimension = "network"
            // oauth-client.env (gitignored) is written by scripts/set-oauth-client.sh.
            val clientFile = rootProject.file("oauth-client.env")
            val fromFile = if (clientFile.exists()) {
                clientFile.readLines().mapNotNull { line ->
                    line.trim().split("=", limit = 2).takeIf { it.size == 2 }?.let { it[0].trim() to it[1].trim() }
                }.toMap()
            } else emptyMap()
            fun setting(name: String): String {
                val env = name.uppercase().replace('.', '_')
                return (providers.gradleProperty(name).orNull ?: System.getenv(env)?.takeIf { it.isNotBlank() } ?: fromFile[env] ?: "")
                    .replace("\\", "").replace("\"", "")
            }
            buildConfigField("String", "GOOGLE_CLIENT_ID", "\"${setting("aquascan.google_client_id")}\"")
            buildConfigField("String", "GOOGLE_CLIENT_SECRET", "\"${setting("aquascan.google_client_secret")}\"")
        }
    }

    // Debug and beta test APKs are signed with a key kept in the repo, so every
    // new test APK, from CI or from any computer, installs over the previous
    // one instead of being refused as a conflict. Debug-only key; store builds
    // are signed separately.
    signingConfigs {
        getByName("debug") {
            storeFile = file("debug.keystore")
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
        // Test builds that run like the store build: R8-optimised, not
        // debuggable (debuggable Compose is several times slower), signed
        // with the debug key so they install without a release key.
        create("beta") {
            initWith(getByName("release"))
            signingConfig = signingConfigs.getByName("debug")
            applicationIdSuffix = ".beta"
            versionNameSuffix = "-beta"
            matchingFallbacks += "release"
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        buildConfig = true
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

// Without its models an APK has no text recognition, and nothing in it says so.
val ocrModels by tasks.registering {
    // The script writes this file last.
    val list = file("src/main/assets/ocr/MODELS.txt")
    doLast { if (!list.exists()) throw GradleException("Text recognition models are missing: run scripts/fetch-ocr-models.py first (see README.md)") }
}
tasks.matching { Regex("pre\\w+(Beta|Release)Build").matches(it.name) }.configureEach { dependsOn(ocrModels) }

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
    // Installs the Compose/AndroidX baseline profiles ahead of time on
    // sideloaded and F-Droid installs (no Play cloud profiles there), so
    // first-run scrolling and animations are compiled, not interpreted.
    implementation("androidx.profileinstaller:profileinstaller:1.4.1")

    // On-device OCR (PaddleOCR models, see scripts/fetch-ocr-models.py).
    implementation("com.microsoft.onnxruntime:onnxruntime-android:1.32.0")

    val camerax = "1.7.0"
    implementation("androidx.camera:camera-core:$camerax")
    implementation("androidx.camera:camera-camera2:$camerax")
    implementation("androidx.camera:camera-lifecycle:$camerax")
    implementation("androidx.camera:camera-view:$camerax")

    testImplementation("org.jetbrains.kotlin:kotlin-test-junit:2.5.0")
    // Android's own org.json is only a stub outside a phone.
    testImplementation("org.json:json:20250517")
}
