import java.time.Duration

plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.library) apply false
    alias(libs.plugins.kotlin.jvm) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.kotlin.serialization) apply false
    alias(libs.plugins.ksp) apply false
    alias(libs.plugins.room) apply false
}

// A test that hangs must not hold up everything else: every test task gives up after six minutes. A module that needs longer
// (the documents lab) says so in its own build file.
subprojects {
    tasks.withType<Test>().configureEach {
        timeout.set(Duration.ofMinutes(6))
    }
}
