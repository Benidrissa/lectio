plugins {
    alias(libs.plugins.kotlin.jvm)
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
    implementation(libs.jsoup)

    testImplementation(libs.junit)
    // Same API line as pdfbox-android 2.0.27 used on the phone: tests turn real and generated PDFs into PdfPage lines with it.
    testImplementation("org.apache.pdfbox:pdfbox:2.0.37")
}
