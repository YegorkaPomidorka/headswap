pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
        // Kadb берёт для сопряжения SPAKE2 с JitPack
        maven("https://jitpack.io") {
            content { includeGroup("com.github.Flyfish233") }
        }
    }
}

rootProject.name = "headswap"
include(":app")
// Свисток: Android-стик в USB ГУ, гонит AOA-поток по Wi-Fi на телефон с Headswap
include(":dongle")
// Протокольное ядро CarPlay (AirPlay/iAP2) на чистой JVM, без android.*; из cardeck v0.1.13 (MIT)
include(":carplay")
