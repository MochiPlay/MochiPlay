plugins {
    kotlin("multiplatform")
    id("com.android.kotlin.multiplatform.library")
    id("com.bitsycore.compose-desktop-native.bridge")
}
kotlin {
    android { namespace = "dev.mochiplay.provider.registry"; compileSdk = 37; minSdk = 23 }
    jvm("desktop")
    mingwX64()
    sourceSets.commonMain.dependencies {
        api(project(":providers:api"))
        implementation(project(":providers:local"))
        implementation(project(":providers:applemusic"))
    }
}
