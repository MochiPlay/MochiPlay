pluginManagement {
    repositories {
        google { content { includeGroupByRegex("com\\.android.*"); includeGroupByRegex("androidx.*"); includeGroupByRegex("com\\.google.*") } }
        mavenCentral()
        gradlePluginPortal()
    }
}
dependencyResolutionManagement {
    repositories {
        google { content { includeGroupByRegex("com\\.android.*"); includeGroupByRegex("androidx.*"); includeGroupByRegex("com\\.google.*") } }
        mavenCentral()
    }
}
rootProject.name = "MochiPlay"
include(":app", ":localization", ":mochiplay-lyrics", ":launchers:android", ":launchers:desktop")
include(":providers:api", ":providers:local", ":providers:registry", ":providers:applemusic")
