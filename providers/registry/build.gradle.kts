plugins {
    kotlin("multiplatform")
    id("com.android.kotlin.multiplatform.library")
}
kotlin {
    android { namespace = "dev.mochiplay.provider.registry"; compileSdk = 37; minSdk = 23 }
    jvm("desktop")
    sourceSets.commonMain.dependencies {
        api(project(":providers:api"))
        implementation(project(":providers:local"))
        implementation(project(":providers:applemusic"))
    }
}
