plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

dependencies {
    api(project(":core:model"))
    implementation(project(":core:text"))
    implementation(libs.kotlinx.coroutines.core)
    implementation(libs.kotlinx.serialization.json)

    testImplementation(project(":core:testing"))
    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
}

// The evaluation kit (EvalPromptDump, EvalReplyCheck) runs only when LECTIO_EVAL_DIR is set. The variable is passed on to the test JVM, and
// the task is never taken as up to date then, because the kit writes files that Gradle does not know about. LECTIO_EVAL_ENGLISH
// (AMERICAN or BRITISH, the default) chooses the spelling of the English the requests ask for.
val evalVariables = listOf("LECTIO_EVAL_DIR", "LECTIO_EVAL_ENGLISH")

tasks.withType<Test>().configureEach {
    if (providers.environmentVariable("LECTIO_EVAL_DIR").isPresent) {
        for (name in evalVariables) providers.environmentVariable(name).orNull?.let { environment(name, it) }
        // Neither up to date nor taken from the build cache: the files the kit reads and writes are not inputs and outputs of the task.
        outputs.upToDateWhen { false }
        outputs.cacheIf { false }
    }
}
