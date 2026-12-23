import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    kotlin("multiplatform")
}

kotlin {
    // Desktop JVM now; Android and iOS targets join once their toolchains are
    // available. JNI code lives in jniMain, shared by desktop and Android.
    jvm("desktop") {
        compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }
    }

    sourceSets {
        val commonMain by getting
        val jniMain by creating { dependsOn(commonMain) }
        val desktopMain by getting {
            dependsOn(jniMain)
            // ONNX Runtime for OCR. compileOnly: the Android app brings
            // onnxruntime-android (same API), the desktop app this jar.
            dependencies { compileOnly("com.microsoft.onnxruntime:onnxruntime:1.32.0") }
        }
        val desktopTest by getting {
            dependencies { implementation("com.microsoft.onnxruntime:onnxruntime:1.32.0") }
        }
        val commonTest by getting {
            dependencies { implementation(kotlin("test")) }
        }
    }
}

// Builds the C++ core and its JNI bridge for the host, for desktop tests.
val coreDir = rootProject.layout.projectDirectory.dir("core")
val nativeDir = coreDir.dir("build-jni")

val configureNativeCore by tasks.registering(Exec::class) {
    group = "native"
    commandLine(
        "cmake", "-S", coreDir.asFile.path, "-B", nativeDir.asFile.path,
        "-DCMAKE_BUILD_TYPE=Release", "-DAQ_BUILD_JNI=ON", "-DAQ_BUILD_TESTS=OFF", "-DAQ_BUILD_TOOLS=OFF",
    )
}

val buildNativeCore by tasks.registering(Exec::class) {
    group = "native"
    dependsOn(configureNativeCore)
    commandLine("cmake", "--build", nativeDir.asFile.path, "--config", "Release")
}

tasks.named<Test>("desktopTest") {
    dependsOn(buildNativeCore)
    environment("ORT_DISABLE_TELEMETRY", "1")
    systemProperty("java.library.path", nativeDir.asFile.path)
    System.getenv("AQ_OCR_MODELS")?.let { systemProperty("aquascan.ocrModels", it) }
    val pageModel = System.getenv("AQ_PAGE_MODEL") ?: rootProject.file("androidApp/src/main/assets/models/pagenet.onnx").path
    systemProperty("aquascan.pageModel", pageModel)
    systemProperty("aquascan.testOutput", layout.buildDirectory.dir("test-output").get().asFile.path)
    testLogging {
        events("passed", "failed", "skipped")
        showStandardStreams = true
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
    }
}
