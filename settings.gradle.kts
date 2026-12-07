pluginManagement {
    repositories {
        // Maven Central rate-limited this repo's CI with HTTP 429 while several workflows resolved
        // dependencies at the same time, which failed a build before a single test ran. Google's mirror of
        // Maven Central serves the same artifacts; Central stays listed so a mirror outage means a slower
        // build rather than a broken one.
        maven("https://maven-central.storage-download.googleapis.com/maven2")
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        maven("https://maven-central.storage-download.googleapis.com/maven2")
        google()
        mavenCentral()
    }
}
rootProject.name = "Arabify"
include(":app")

// A fixture app, not a game: proves an input binding survives Arabicization on a device.
include(":fixtures:binding-button")
