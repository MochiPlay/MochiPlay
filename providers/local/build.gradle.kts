plugins {
    kotlin("multiplatform")
    kotlin("plugin.serialization")
    id("com.android.kotlin.multiplatform.library")
    id("com.bitsycore.compose-desktop-native.bridge")
}
kotlin {
    android { namespace = "dev.mochiplay.provider.local"; compileSdk = 37; minSdk = 23 }
    jvm("desktop")
    mingwX64()
    sourceSets.commonMain.dependencies {
        api(project(":providers:api"))
        implementation("com.squareup.okio:okio:3.16.4")
        implementation("io.ktor:ktor-http:3.4.3")
    }
}
