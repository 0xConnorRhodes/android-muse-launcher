import java.io.File
import java.util.Properties

// Chaquopy buildPython: same 3.11 as the bundled runtime. Env var wins,
// then a python3.11 on PATH.
fun findBuildPython(): String? {
    System.getenv("MUSE_BUILD_PYTHON")?.let { return it }
    System.getenv("PATH")?.split(File.pathSeparator)?.forEach { dir ->
        val candidate = File(dir, "python3.11")
        if (candidate.canExecute()) return candidate.absolutePath
    }
    return null
}

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("com.chaquo.python")
}
// Version is read from version.properties (gitignored, bumped by the
// release tooling) so release bumps don't dirty this file.
val versionProps = Properties().apply {
    val f = rootProject.file("version.properties")
    if (f.isFile) f.inputStream().use { load(it) }
}

android {
    namespace = "com.connor.muse_launcher"
    compileSdk = 35
    buildToolsVersion = "35.0.0"

    defaultConfig {
        applicationId = "com.connor.muse_launcher"
        minSdk = 26
        targetSdk = 35
        versionCode = (versionProps.getProperty("versionCode") ?: "1").toInt()
        versionName = versionProps.getProperty("versionName") ?: "1.0"

        ndk {
            // arm64 for the device, x86_64 for the e2e emulator.
            // Python 3.11 covers both ABIs in Chaquopy 17.
            abiFilters += listOf("arm64-v8a", "x86_64")
        }

        // Content hash of the app source, passed by the release tooling as
        // -Papp.sourceHash and read back out of the built APK: without this
        // field a fresh build looks stale and the release refuses to deploy
        // it.
        buildConfigField(
            "String",
            "SOURCE_HASH",
            "\"SRCHASH:" + providers.gradleProperty("app.sourceHash").getOrElse("dev") + "\""
        )
    }

    buildTypes {
        release { isMinifyEnabled = false }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    buildFeatures { compose = true; buildConfig = true }
    testOptions { unitTests { isIncludeAndroidResources = true } }
    packaging { resources.excludes += "/META-INF/{AL2.0,LGPL2.1}" }
}

chaquopy {
    defaultConfig {
        // Python 3.11, same interpreter muse-gadget-everywhere ships. The
        // host buildPython must also be 3.11: MUSE_BUILD_PYTHON overrides,
        // then a python3.11 on PATH (the repo's shell.nix provides one).
        // Unset, Chaquopy falls back to its own python3.11 lookup and
        // errors with guidance.
        version = "3.11"
        findBuildPython()?.let { buildPython(it) }
        pip {
            install("-r", "requirements-android.txt")
        }
    }
    sourceSets {
        getByName("main") {
            // Our Android overlay plus upstream musegadget straight from the
            // submodule: no fork, no copy, never patched (see README). The
            // submodule sits at the app root, one level above this module.
            srcDirs("src/main/python", "../vendor/muse-gadget-sdk/linux/src")
        }
    }
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2024.12.01")
    implementation(composeBom)
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.activity:activity-ktx:1.9.3")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.lifecycle:lifecycle-viewmodel-ktx:2.8.7")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.material3:material3")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")
    testImplementation("junit:junit:4.13.2")
    // org.json (NavResult JSON shapes) needs the android stubs on the JVM.
    testImplementation("org.robolectric:robolectric:4.14.1")
}
