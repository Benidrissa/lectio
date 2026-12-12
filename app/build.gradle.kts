plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

// Release signing comes from the environment, so the key never lives in the repository. See .github/workflows/android.yml.
val releaseKeystore: String? = System.getenv("LECTIO_KEYSTORE_PATH")

// The Google client the synchronisation presents itself as (see docs/decisions.md, 28) comes from the environment too, so that it
// is not in the repository either. A build made with it asks the person for their Google address only; a build made without it
// asks for a client of their own as well, in the settings.
fun fromEnvironment(name: String): String = System.getenv(name).orEmpty().trim().filter { it.isLetterOrDigit() || it in "-_." }
val googleClientId: String = fromEnvironment("LECTIO_GOOGLE_CLIENT_ID")
val googleClientSecret: String = fromEnvironment("LECTIO_GOOGLE_CLIENT_SECRET")

android {
    namespace = "io.github.benidrissa.lectio.app"
    compileSdk = libs.versions.compileSdk.get().toInt()

    defaultConfig {
        applicationId = "io.github.benidrissa.lectio"
        minSdk = libs.versions.minSdk.get().toInt()
        targetSdk = libs.versions.targetSdk.get().toInt()
        versionCode = 30
        versionName = "0.4.21"
        buildConfigField("String", "GOOGLE_CLIENT_ID", "\"$googleClientId\"")
        buildConfigField("String", "GOOGLE_CLIENT_SECRET", "\"$googleClientSecret\"")
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        // Each on-device test starts from a clean app, so one test's documents or crash cannot disturb the next.
        testInstrumentationRunnerArguments["clearPackageData"] = "true"
    }

    signingConfigs {
        // Made for this repository alone, so that any debug build can update an earlier one, whoever built it. It protects nothing
        // and is meant to be public.
        getByName("debug") {
            storeFile = file("debug.keystore")
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
        if (releaseKeystore != null) {
            create("release") {
                storeFile = file(releaseKeystore)
                storePassword = System.getenv("LECTIO_KEYSTORE_PASSWORD")
                keyAlias = System.getenv("LECTIO_KEY_ALIAS")
                keyPassword = System.getenv("LECTIO_KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        debug {
            // Anyone can sign an update with the public debug key, so debug builds are a separate app that releases never share.
            applicationIdSuffix = ".debug"
        }
        release {
            // Shrinking is off for now: a shrunk build cannot be tried on a device from this machine, and an app that crashes at start
            // because R8 removed something that a native library looks up by name would be worse than a bigger download. It comes back
            // once a release build has been exercised on a device in CI.
            isMinifyEnabled = false
            isShrinkResources = false
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            // Without the owner's key (a build on another machine), the checked-in debug key signs the release too, so that anyone can
            // install it. The real key only exists on the owner's machine and in CI secrets.
            signingConfig = signingConfigs.getByName(if (releaseKeystore != null) "release" else "debug")
        }
    }

    // The voice and model engines are native code: one APK per processor family keeps the download small. No universal APK is
    // built: it carried every family at once, at more than twice the size.
    splits {
        abi {
            isEnable = true
            reset()
            include("arm64-v8a", "armeabi-v7a", "x86_64")
            isUniversalApk = false
        }
    }

    dependenciesInfo {
        includeInApk = false
        includeInBundle = false
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    packaging {
        // libsherpa-onnx-jni.so needs only libonnxruntime.so (checked with readelf on the 1.13.8 AAR, every ABI): the C and C++ API
        // wrappers beside it are never loaded by the Kotlin classes, and weigh about 5 MB for each ABI.
        jniLibs.excludes += setOf("**/libsherpa-onnx-c-api.so", "**/libsherpa-onnx-cxx-api.so")
        resources.excludes +=
            setOf(
                "DebugProbesKt.bin",
                "kotlin-tooling-metadata.json",
                "META-INF/*.version",
                "META-INF/DEPENDENCIES",
                "META-INF/LICENSE*",
                "META-INF/NOTICE*",
                "META-INF/AL2.0",
                "META-INF/LGPL2.1",
            )
    }

    lint {
        checkDependencies = true
        abortOnError = false
        // Lint runs on its own (`:app:lintDebug`, also in CI); repeating it inside every release build costs many minutes.
        checkReleaseBuilds = false
    }

    testOptions {
        // On-device tests each run in their own process: if the app crashes in one, the others still run and report.
        execution = "ANDROIDX_TEST_ORCHESTRATOR"
        unitTests.isIncludeAndroidResources = true
        unitTests.isReturnDefaultValues = true
    }
}

dependencies {
    implementation(project(":core:model"))
    implementation(project(":core:text"))
    implementation(project(":core:parsing"))
    implementation(project(":core:coach"))
    implementation(project(":core:quiz"))
    implementation(project(":core:data"))
    implementation(project(":core:importer"))
    implementation(project(":core:speech"))
    implementation(project(":core:ai"))
    implementation(project(":core:translate"))
    implementation(project(":core:sync"))
    implementation(project(":core:ui"))
    implementation(project(":feature:library"))
    implementation(project(":feature:document"))
    implementation(project(":feature:reader"))
    implementation(project(":feature:player"))
    implementation(project(":feature:practice"))
    implementation(project(":feature:reviews"))
    implementation(project(":feature:progress"))
    implementation(project(":feature:settings"))
    implementation(project(":core:feed"))
    implementation(project(":core:engagement"))
    implementation(project(":feature:feed"))
    implementation(project(":feature:tutor"))

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.navigation.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.process)
    implementation(libs.work.runtime.ktx)
    implementation(libs.kotlinx.coroutines.android)
    debugImplementation(libs.compose.ui.tooling)

    testImplementation(libs.junit)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
    testImplementation(libs.androidx.test.ext.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.compose.ui.test.junit4)
    testImplementation(libs.work.testing)
    testImplementation(project(":core:testing"))
    debugImplementation(libs.compose.ui.test.manifest)

    androidTestImplementation(libs.androidx.test.runner)
    androidTestUtil("androidx.test:orchestrator:1.6.1")
    androidTestImplementation(libs.androidx.test.rules)
    androidTestImplementation(libs.androidx.test.core)
    androidTestImplementation(libs.androidx.test.ext.junit)
    androidTestImplementation(libs.androidx.test.espresso.core)
    androidTestImplementation(libs.kotlinx.coroutines.android)
    androidTestImplementation(project(":core:model"))
    androidTestImplementation(project(":core:ui"))
    androidTestImplementation(platform(libs.compose.bom))
    androidTestImplementation(libs.compose.ui.test.junit4)
}
