plugins {
    kotlin("multiplatform")
    id("org.jetbrains.compose")
    id("org.jetbrains.kotlin.plugin.compose")
    id("com.bitsycore.compose-desktop-native.bridge")
}

// Build the C++/WinRT bridge with the Windows SDK, independently of Kotlin/Native's MinGW toolchain.
val smtcDir = layout.buildDirectory.dir("smtc")
val configureSmtc = tasks.register<Exec>("configureSmtc") {
    inputs.file("src/smtc/CMakeLists.txt")
    outputs.file(smtcDir.map { it.file("CMakeCache.txt") })
    commandLine("cmake", "-S", "src/smtc", "-B", smtcDir.get(), "-A", "x64")
}
val buildSmtc = tasks.register<Exec>("buildSmtc") {
    dependsOn(configureSmtc)
    inputs.dir("src/smtc")
    outputs.file(smtcDir.map { it.file("Release/MochiSmtc.dll") })
    commandLine("cmake", "--build", smtcDir.get(), "--config", "Release")
}

val mpvRuntime = configurations.create("mpvRuntime") { isTransitive = false }
dependencies {
    add(mpvRuntime.name, "org.openani.mediamp:mediamp-mpv-runtime-windows-x64:0.5.3@jar")
}

kotlin {
    mingwX64 {
        binaries.executable {
            baseName = "MochiPlay"
            entryPoint = "dev.mochiplay.desktop.main"
            linkerOpts("-lcomdlg32", "-lole32", "-lcomctl32", "-lwininet", "-lwinhttp", "-lws2_32", "-lcrypt32")
            freeCompilerArgs += "-Xbackend-threads=0"
            if (buildType == org.jetbrains.kotlin.gradle.plugin.mpp.NativeBuildType.RELEASE) {
                binaryOptions["smallBinary"] = "true"
                linkerOpts("-Wl,--gc-sections", "-Wl,-s", "-Wl,--subsystem,windows")
            }
            val provision = tasks.register<Copy>("provisionMpv${buildType.name.lowercase().replaceFirstChar(Char::uppercase)}") {
                from(mpvRuntime.elements.map { zipTree(it.single()) }) {
                    include("*.dll")
                    exclude("mediampv.dll")
                }
                from(buildSmtc)
                into(outputDirectory)
            }
            linkTaskProvider.configure { dependsOn(provision) }
            if (buildType == org.jetbrains.kotlin.gradle.plugin.mpp.NativeBuildType.RELEASE) {
                val releaseDir = outputDirectory
                val linkRelease = linkTaskProvider
                val strippedDir = layout.buildDirectory.dir("windows-native-stripped")
                val stripRelease = tasks.register("stripWindowsRelease") {
                    group = "build"
                    description = "Copy and strip COFF symbols from the Windows x64 release executable."
                    dependsOn(linkRelease)
                    mustRunAfter("provisionSkikoDllReleaseMingwX64", "provisionSkikoIcuReleaseMingwX64")
                    val exeFile = releaseDir.resolve("MochiPlay.exe")
                    inputs.file(exeFile)
                    outputs.dir(strippedDir)
                    doLast {
                        val outDir = strippedDir.get().asFile
                        outDir.mkdirs()
                        val dst = outDir.resolve("MochiPlay.exe")
                        exeFile.copyTo(dst, overwrite = true)
                        val konanStrip = File(System.getProperty("user.home"), ".konan/dependencies")
                            .listFiles { f -> f.isDirectory && f.name.startsWith("msys2-mingw-w64-x86_64") }
                            ?.sortedByDescending { it.name }
                            ?.map { it.resolve("bin/strip.exe") }
                            ?.firstOrNull { it.isFile }
                        val stripCmd = konanStrip?.absolutePath ?: "strip"
                        val proc = ProcessBuilder(stripCmd, "--strip-all", dst.absolutePath)
                            .inheritIO()
                            .start()
                        val code = proc.waitFor()
                        check(code == 0) { "strip failed with exit code $code using $stripCmd" }
                    }
                }
                tasks.register<Zip>("packageWindowsNative") {
                    group = "distribution"
                    description = "Bundle the Windows x64 executable, media libraries and Compose resources."
                    dependsOn(stripRelease, "provisionSkikoDllReleaseMingwX64", "provisionSkikoIcuReleaseMingwX64")
                    archiveFileName.set("MochiPlay-Windows-x64-Native.zip")
                    destinationDirectory.set(rootProject.layout.buildDirectory.dir("distributions"))
                    from(strippedDir) {
                        into("MochiPlay")
                        include("MochiPlay.exe")
                    }
                    from(releaseDir) {
                        into("MochiPlay")
                        include("*.dll", "icudtl.dat", "data.kres")
                    }
                }
            }
        }
    }
    sourceSets.mingwX64Main.dependencies {
        implementation(project(":app"))
        implementation(project(":providers:registry"))
        implementation(project(":native-ui"))
        implementation("com.bitsycore.compose:desktop-native-window:${composeDesktopNative.version}")
    }
}

compose.desktop {
    native {
        icon { light.from(fileTree("src/main/icons") { include("mochiplay-*.png") }) }
        fonts {
            bundleNotoSans.set(false)
            bundleNotoSansItalic.set(false)
            bundleNotoSansMono.set(false)
        }
    }
}
