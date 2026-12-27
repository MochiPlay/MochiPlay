plugins {
    kotlin("multiplatform")
    kotlin("plugin.serialization")
    id("com.android.kotlin.multiplatform.library")
}

kotlin {
    android {
        namespace = "dev.mochiplay.provider.applemusic"
        compileSdk = 37
        minSdk = 23
    }
    jvm("desktop")
    listOf("androidMain", "desktopMain").forEach {
        sourceSets.getByName(it).kotlin.srcDir("src/jvmMain/kotlin")
    }
    sourceSets {
        commonMain.dependencies {
            api(project(":providers:api"))
            api("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.10.2")
            api("org.jetbrains.kotlinx:kotlinx-serialization-json:1.10.0")
        }
        commonTest.dependencies {
            implementation(kotlin("test"))
        }
        named("desktopTest").dependencies {
            implementation(kotlin("test"))
            implementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.10.2")
        }
    }
}
