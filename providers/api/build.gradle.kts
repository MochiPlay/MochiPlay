plugins {
    kotlin("multiplatform")
    kotlin("plugin.serialization")
    id("com.android.kotlin.multiplatform.library")
}
kotlin {
    android { namespace = "dev.mochiplay.provider"; compileSdk = 37; minSdk = 23 }
    jvm("desktop")
    sourceSets.commonMain.dependencies {
        api(project(":localization"))
        api("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.10.2")
        api("org.jetbrains.kotlinx:kotlinx-serialization-json:1.10.0")
    }
}
