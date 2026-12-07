import java.time.Duration

plugins {
    alias(libs.plugins.android.library)
}

// The documents lab: no code of its own, only tests that run real documents through the real import pipeline, the coach and the
// question engine, and write readable reports to build/real-documents. The documents are named by environment variables
// (LECTIO_SAMPLES_DIR, LECTIO_SAMPLES_FILES); without them the tests skip themselves.
android {
    namespace = "io.github.benidrissa.lectio.lab"
    compileSdk = libs.versions.compileSdk.get().toInt()
    defaultConfig {
        minSdk = libs.versions.minSdk.get().toInt()
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    testOptions {
        unitTests.isIncludeAndroidResources = true
        unitTests.isReturnDefaultValues = true
        unitTests.all {
            it.maxHeapSize = "4g"
            // Hundreds of megabytes of real textbooks take a while.
            it.timeout.set(Duration.ofMinutes(120))
            // The documents come from outside the build, so a result can never be reused.
            it.inputs.property("lectio.samples", (System.getenv("LECTIO_SAMPLES_DIR") ?: "") + "|" + (System.getenv("LECTIO_SAMPLES_FILES") ?: ""))
            it.outputs.upToDateWhen { false }
            it.outputs.cacheIf { false }
        }
    }
}

dependencies {
    testImplementation(project(":core:model"))
    testImplementation(project(":core:text"))
    testImplementation(project(":core:parsing"))
    testImplementation(project(":core:coach"))
    testImplementation(project(":core:quiz"))
    testImplementation(project(":core:data"))
    testImplementation(project(":core:importer"))
    testImplementation(libs.kotlinx.coroutines.android)
    // The importer's constructor names an OkHttpClient; the synthetic documents are written with PdfBox-Android.
    testImplementation(libs.okhttp)
    testImplementation(libs.pdfbox.android)
    testImplementation(libs.junit)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
    testImplementation(libs.androidx.test.ext.junit)
    testImplementation(libs.kotlinx.coroutines.test)
}
