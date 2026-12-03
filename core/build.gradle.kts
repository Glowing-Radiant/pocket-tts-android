plugins {
    alias(libs.plugins.kotlin.jvm)
}

kotlin {
    jvmToolchain(17)
}

dependencies {
    // The Android app supplies onnxruntime-android at runtime; both artifacts expose the same
    // ai.onnxruntime Java API, so this module compiles against the desktop jar.
    compileOnly(libs.onnxruntime.jvm)
    implementation(libs.kotlinx.serialization.json)

    testImplementation(libs.onnxruntime.jvm)
    testImplementation(libs.junit)
}

tasks.test {
    // Golden tests need the model bundle; point POCKET_TTS_BUNDLE / POCKET_TTS_GOLDEN at it.
    environment("POCKET_TTS_BUNDLE", System.getenv("POCKET_TTS_BUNDLE") ?: "")
    environment("POCKET_TTS_BUNDLE_ALT", System.getenv("POCKET_TTS_BUNDLE_ALT") ?: "")
    environment("POCKET_TTS_MODELS", System.getenv("POCKET_TTS_MODELS") ?: "")
    environment("POCKET_TTS_GOLDEN", System.getenv("POCKET_TTS_GOLDEN") ?: "")
    maxHeapSize = "2g"
    testLogging { events("passed", "failed", "skipped"); showStandardStreams = true; exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL }
}
