plugins {
    kotlin("jvm")
    id("org.jetbrains.compose")
    id("org.jetbrains.kotlin.plugin.compose")
}
kotlin.sourceSets.main { kotlin.srcDir("src/local/kotlin") }
dependencies {
    implementation(project(":app"))
    implementation(project(":providers:registry"))
    implementation(compose.desktop.currentOs)
}
compose.desktop {
    application {
        mainClass = "dev.mochiplay.desktop.MainKt"
        nativeDistributions {
            packageName = "MochiPlay"
            packageVersion = "1.0.0"
            windows { iconFile.set(project.file("src/main/icons/MochiPlay.ico")) }
            macOS { iconFile.set(project.file("src/main/icons/MochiPlay.icns")) }
            linux { iconFile.set(project.file("src/main/resources/mochiplay.png")) }
            modules("java.net.http", "jdk.unsupported", "jdk.crypto.ec", "java.sql", "java.logging", "java.management")
        }
    }
}
