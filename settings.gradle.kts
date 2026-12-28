pluginManagement {
    repositories {
        google { content { includeGroupByRegex("com\\.android.*"); includeGroupByRegex("androidx.*"); includeGroupByRegex("com\\.google.*") } }
        maven("https://maven.bitsycore.com/releases") { content { includeGroupByRegex("com\\.bitsycore(\\..*)?") } }
        mavenCentral()
        gradlePluginPortal()
    }
}
dependencyResolutionManagement {
    repositories {
        google { content { includeGroupByRegex("com\\.android.*"); includeGroupByRegex("androidx.*"); includeGroupByRegex("com\\.google.*") } }
        maven("https://maven.bitsycore.com/releases") { content { includeGroupByRegex("com\\.bitsycore(\\..*)?") } }
        maven("https://jitpack.io") { content { includeGroup("com.github.HChenX") } }
        mavenCentral()
    }
}
rootProject.name = "MochiPlay"
include(":app", ":localization", ":mochiplay-lyrics", ":launchers:android", ":launchers:desktop")
include(":native-ui", ":launchers:windows")
include(":providers:api", ":providers:local", ":providers:registry", ":providers:applemusic")
