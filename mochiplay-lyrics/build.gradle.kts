plugins {
    kotlin("multiplatform")
    id("com.android.kotlin.multiplatform.library")
    id("org.jetbrains.compose")
    id("org.jetbrains.kotlin.plugin.compose")
    id("com.bitsycore.compose-desktop-native.bridge")
}

kotlin {
    android {
        namespace = "dev.mochiplay.lyrics"
        compileSdk = 37
        minSdk = 23
        androidResources.enable = true
    }
    jvm("desktop")
    mingwX64()

    sourceSets {
        commonMain.dependencies {
            api("org.jetbrains.compose.runtime:runtime:1.12.2")
            api("org.jetbrains.compose.ui:ui:1.12.2")
            implementation("org.jetbrains.compose.components:components-resources:1.12.2")
            implementation("org.jetbrains.compose.foundation:foundation:1.12.2")
            implementation("org.jetbrains.compose.animation:animation-core:1.12.2")
            implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.10.2")
        }
        // Both targets have java.text and SAX. Keep the platform bridge out of commonMain.
        androidMain { kotlin.srcDir("src/jvmSharedMain/kotlin") }
        named("desktopMain") { kotlin.srcDir("src/jvmSharedMain/kotlin") }
        for (target in listOf("desktopMain", "mingwX64Main")) {
            named(target) { kotlin.srcDir("src/skiaMain/kotlin") }
        }
        for (target in listOf("desktopTest", "mingwX64Test")) {
            named(target) { kotlin.srcDir("src/sharedChecks/kotlin") }
        }
        named("desktopTest").dependencies {
            implementation(kotlin("test"))
            implementation(compose.desktop.currentOs)
        }
        named("mingwX64Test") {
            // Repository policy ignores conventional *Test source directories.
            kotlin.srcDir("src/mingwX64Checks/kotlin")
            dependencies { implementation(kotlin("test")) }
        }
    }
}

compose.resources {
    packageOfResClass = "dev.mochiplay.lyrics.resources"
    for (target in listOf("desktopMain", "mingwX64Main")) {
        customDirectory(target, provider { layout.projectDirectory.dir("src/skiaMain/composeResources") })
    }
}

// The bridge provisions the executable directory, not the native test runner.
val provisionLyricsTestSkia = tasks.register<Copy>("provisionLyricsTestSkia") {
    dependsOn("provisionSkikoDllDebugMingwX64", "provisionSkikoIcuDebugMingwX64", "packageDebugComposeResourcesMingwX64")
    from(layout.buildDirectory.dir("bin/mingwX64/debugExecutable")) {
        include("skiko-windows-x64.dll", "icudtl.dat", "data.kres")
    }
    into(layout.buildDirectory.dir("bin/mingwX64/debugTest"))
}
tasks.named("mingwX64Test") { dependsOn(provisionLyricsTestSkia) }
