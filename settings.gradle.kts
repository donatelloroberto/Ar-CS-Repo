pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
        maven("https://jitpack.io")
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
        maven("https://jitpack.io")
    }
}

rootProject.name = "ArabicProviders"

include(
    "FaselHD",
    "MyCima",
    "CimaLeek",
    "EgyBest",
    "EgyDead",
    "ArabSeed"
    // Uncomment for local template testing only:
    // "ExampleProvider"
)
