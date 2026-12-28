plugins {
    kotlin("multiplatform")
    kotlin("plugin.serialization")
    id("com.android.kotlin.multiplatform.library")
    id("org.jetbrains.compose")
    id("org.jetbrains.kotlin.plugin.compose")
    id("com.bitsycore.compose-desktop-native.bridge")
}

compose.resources {
    packageOfResClass = "dev.mochiplay.app.resources"
}

val os = System.getProperty("os.name").lowercase()
val arch = if (System.getProperty("os.arch").contains("aarch64")) "arm64" else "x64"
val host = when {
    os.contains("windows") -> "windows"
    os.contains("mac") -> "macos"
    else -> "linux"
}

kotlin {
    android {
        namespace = "dev.mochiplay.app"
        compileSdk = 37
        minSdk = 23
        androidResources { enable = true }
    }
    jvm("desktop")
    mingwX64()
    sourceSets {
        commonMain.dependencies {
            api(project(":providers:api"))
            implementation(project(":mochiplay-lyrics"))
            implementation("org.jetbrains.compose.components:components-resources:1.12.2")
            api("org.jetbrains.compose.runtime:runtime:1.12.2")
            api("org.jetbrains.compose.foundation:foundation:1.12.2")
            api("org.jetbrains.compose.ui:ui:1.12.2")
            implementation("com.squareup.okio:okio:3.16.4")
            implementation("io.ktor:ktor-client-core:3.4.3")
        }
        listOf("androidMain", "desktopMain").forEach { name ->
            named(name).dependencies {
                implementation("io.ktor:ktor-client-okhttp:3.4.3")
                implementation("io.github.feice11:mochi-compose:0.7.0")
                implementation("io.github.feice11:mochi-ios:0.7.0")
                implementation("io.github.feice11:mochi-icons:0.7.0")
                implementation("io.github.alexzhirkevich:qrose:1.1.2")
            }
        }
        mingwX64Main.dependencies {
            implementation(project(":native-ui"))
            implementation("io.ktor:ktor-client-winhttp:3.4.3")
            implementation("org.jetbrains.kotlinx:atomicfu:0.31.0")
        }
        androidMain {
            kotlin.srcDir("src/jvmMain/kotlin")
            dependencies {
                implementation(project(":providers:applemusic"))
                implementation("androidx.activity:activity-compose:1.13.1")
                implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
                implementation("com.github.HChenX:SuperLyricApi:4.0")
                for (lib in listOf("exoplayer", "exoplayer-hls", "session", "ui")) implementation("androidx.media3:media3-$lib:1.11.2")
            }
        }
        for (target in listOf("desktopMain", "mingwX64Main")) {
            named(target) { kotlin.srcDir("src/desktopSharedMain/kotlin") }
        }
        named("desktopTest") {
            kotlin.srcDir("src/desktopChecks/kotlin")
            dependencies { implementation(kotlin("test")) }
        }
        named("desktopMain") {
            kotlin.srcDir("src/jvmMain/kotlin")
            dependencies {
                implementation(compose.desktop.currentOs)
                // MediaMP declares Material 3 on both edges, but its mpv backend uses neither the theme nor widgets.
                implementation("org.openani.mediamp:mediamp-mpv:0.5.3") {
                    exclude(group = "org.jetbrains.compose.material3")
                }
                runtimeOnly("org.openani.mediamp:mediamp-mpv-runtime-$host-$arch:0.5.3") {
                    exclude(group = "org.jetbrains.compose.material3")
                }
                implementation("dev.nucleusframework:nucleus.media-control:2.5.18")
                implementation("net.jthink:jaudiotagger:3.0.1")
                implementation("org.jetbrains.kotlinx:kotlinx-coroutines-swing:1.10.2")
            }
        }
    }
}
