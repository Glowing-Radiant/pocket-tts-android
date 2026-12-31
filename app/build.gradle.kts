import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

// Release signing credentials come from keystore.properties (git-ignored; for local release
// builds) or from the environment (CI). Without them the release build falls back to the debug
// key, so `assembleRelease` still works for anyone who clones this repository.
val keystoreProperties = Properties().apply {
    val file = rootProject.file("keystore.properties")
    if (file.isFile) file.inputStream().use { load(it) }
}

fun signingSetting(property: String, environment: String): String? =
    (keystoreProperties.getProperty(property) ?: System.getenv(environment))?.takeIf { it.isNotBlank() }

val releaseStoreFile = signingSetting("storeFile", "POCKET_TTS_KEYSTORE")?.let(::file)
val releaseStorePassword = signingSetting("storePassword", "POCKET_TTS_KEYSTORE_PASSWORD")
val releaseKeyAlias = signingSetting("keyAlias", "POCKET_TTS_KEY_ALIAS") ?: "pocket-tts"
val releaseKeyPassword = signingSetting("keyPassword", "POCKET_TTS_KEY_PASSWORD") ?: releaseStorePassword
val hasReleaseSigningKey = releaseStoreFile?.isFile == true && releaseStorePassword != null

android {
    namespace = "dev.pockettts.android"
    compileSdk = 36

    defaultConfig {
        applicationId = "dev.pockettts.android"
        minSdk = 26
        targetSdk = 36
        versionCode = 4
        versionName = "0.3.0"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        ndk { abiFilters += listOf("arm64-v8a", "x86_64") }
    }

    signingConfigs {
        if (hasReleaseSigningKey) {
            create("release") {
                storeFile = releaseStoreFile
                storePassword = releaseStorePassword
                keyAlias = releaseKeyAlias
                keyPassword = releaseKeyPassword
                // minSdk is 26, so the v1 (JAR) signature is dead weight.
                enableV1Signing = false
                enableV2Signing = true
                enableV3Signing = true
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            // The real release key when it is configured, otherwise the debug key so that
            // `assembleRelease` still produces an installable APK out of the box.
            signingConfig = signingConfigs.findByName("release") ?: signingConfigs.getByName("debug")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures { compose = true }
    // Unit tests run the storage code on the PC; the few Android calls in it (logging) do nothing there.
    testOptions { unitTests.isReturnDefaultValues = true }
    packaging {
        jniLibs { useLegacyPackaging = false }
    }
}

kotlin {
    jvmToolchain(17)
}

dependencies {
    implementation(project(":core"))
    implementation(libs.onnxruntime.android)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons)

    testImplementation(libs.junit)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.junit)
}
