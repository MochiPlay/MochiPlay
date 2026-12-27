plugins {
    kotlin("multiplatform")
    kotlin("plugin.serialization")
    id("com.android.kotlin.multiplatform.library")
}
kotlin {
    android { namespace = "dev.mochiplay.provider.local"; compileSdk = 37; minSdk = 23 }
    jvm("desktop")
    listOf("androidMain", "desktopMain").forEach { sourceSets.getByName(it).kotlin.srcDir("src/jvmMain/kotlin") }
    sourceSets.commonMain.dependencies {
        api(project(":providers:api"))
    }
}
