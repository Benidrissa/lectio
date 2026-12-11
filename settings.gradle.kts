pluginManagement {
    repositories {
        google {
            content {
                includeGroupByRegex("com\\.android.*")
                includeGroupByRegex("com\\.google.*")
                includeGroupByRegex("androidx.*")
            }
        }
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
        // sherpa-onnx (offline neural voices) publishes its Android library only as a GitHub release asset.
        ivy {
            name = "sherpaOnnxReleases"
            url = uri("https://github.com/k2-fsa/sherpa-onnx/releases/download")
            patternLayout { artifact("v[revision]/[artifact]-[revision].[ext]") }
            metadataSources { artifact() }
            content { includeGroup("com.k2fsa.sherpa.onnx") }
        }
        // Tesseract4Android (on-device OCR) is only published on JitPack.
        maven {
            name = "jitpack"
            url = uri("https://jitpack.io")
            content { includeGroup("cz.adaptech.tesseract4android") }
        }
    }
}

rootProject.name = "Lectio"

include(
    ":app",
    ":core:model",
    ":core:text",
    ":core:parsing",
    ":core:coach",
    ":core:quiz",
    ":core:testing",
    ":core:data",
    ":core:importer",
    ":core:speech",
    ":core:ai",
    ":core:translate",
    ":core:ui",
    ":core:lab",
    ":core:feed",
    ":core:engagement",
    ":core:tutor",
    ":core:highlight",
    ":core:sync",
    ":feature:feed",
    ":feature:library",
    ":feature:document",
    ":feature:reader",
    ":feature:player",
    ":feature:practice",
    ":feature:reviews",
    ":feature:progress",
    ":feature:settings",
    ":feature:tutor",
)
