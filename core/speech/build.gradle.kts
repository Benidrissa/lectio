plugins {
    alias(libs.plugins.android.library)
}

android {
    namespace = "io.github.benidrissa.lectio.speech"
    compileSdk = libs.versions.compileSdk.get().toInt()
    defaultConfig {
        minSdk = libs.versions.minSdk.get().toInt()
        consumerProguardFiles("consumer-rules.pro")
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    testOptions {
        unitTests.isIncludeAndroidResources = true
        unitTests.isReturnDefaultValues = true
    }
}

dependencies {
    api(project(":core:model"))
    implementation(libs.androidx.core.ktx)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.okhttp)
    implementation(libs.commons.compress)
    implementation(libs.media3.exoplayer)
    implementation(libs.media3.session)
    implementation(libs.media3.common)
    // Offline neural voices. NOT the 2.0.x line of the catalogue (libs.sherpa.onnx = 2.0.3): since 2.0.0 the native library no
    // longer contains espeak-ng ("--vits-data-dir is deprecated and ignored in sherpa-onnx >= v2.0.0"), so Piper and Kokoro cannot
    // turn French text into phonemes any more. 1.13.8 is the last release that still does: its C++ sources use the espeak-ng data
    // directory, and its libsherpa-onnx-jni.so contains espeak-ng's data-file names ("phontab"), that of 2.0.3 does not. The voice
    // archives of the "tts-models" release still ship the espeak-ng-data that it needs. The Ivy repository of
    // settings.gradle.kts resolves any release tag, so no change outside this module is needed.
    // "strictly": if another module also asks for sherpa-onnx 2.0.x, the build fails loudly instead of silently taking the newer
    // library and losing French phonemes on the phone.
    implementation("com.k2fsa.sherpa.onnx:sherpa-onnx") {
        version { strictly("1.13.8") }
        artifact { type = "aar" }
    }

    testImplementation(libs.junit)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
    testImplementation(libs.androidx.test.ext.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.okhttp.mockwebserver)
}
