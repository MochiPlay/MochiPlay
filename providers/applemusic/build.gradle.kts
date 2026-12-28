plugins {
    kotlin("multiplatform")
    kotlin("plugin.serialization")
    id("com.android.kotlin.multiplatform.library")
    id("com.bitsycore.compose-desktop-native.bridge")
}

kotlin {
    android {
        namespace = "dev.mochiplay.provider.applemusic"
        compileSdk = 37
        minSdk = 23
    }
    jvm("desktop")
    mingwX64()
    listOf("androidMain", "desktopMain").forEach {
        sourceSets.getByName(it).kotlin.srcDir("src/jvmMain/kotlin")
    }
    sourceSets {
        commonMain.dependencies {
            api(project(":providers:api"))
            api("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.10.2")
            api("org.jetbrains.kotlinx:kotlinx-serialization-json:1.10.0")
            implementation("com.squareup.okio:okio:3.16.4")
            implementation("io.ktor:ktor-client-core:3.4.3")
            implementation("io.ktor:ktor-http:3.4.3")
            implementation("com.ionspin.kotlin:bignum:0.4.0")
            implementation("org.jetbrains.kotlinx:atomicfu:0.31.0")
            implementation("org.kotlincrypto.hash:sha1:0.8.0")
            implementation("org.kotlincrypto.hash:sha2:0.8.0")
            implementation("org.kotlincrypto.hash:md:0.8.0")
            implementation("org.kotlincrypto.macs:hmac-sha1:0.8.0")
            implementation("org.kotlincrypto.macs:hmac-sha2:0.8.0")
            implementation("org.kotlincrypto.random:crypto-rand:0.6.0")
            implementation("dev.whyoleg.cryptography:cryptography-core:0.6.0")
            implementation("dev.whyoleg.cryptography:cryptography-provider-optimal:0.6.0")
        }
        listOf("androidMain", "desktopMain").forEach { name ->
            named(name).dependencies {
                implementation("io.ktor:ktor-client-okhttp:3.4.3")
            }
        }
        mingwX64Main.dependencies {
            implementation("io.ktor:ktor-client-winhttp:3.4.3")
        }
        commonTest.dependencies {
            implementation(kotlin("test"))
        }
        named("desktopTest") {
            kotlin.srcDir("src/desktopChecks/kotlin")
            dependencies {
                implementation(kotlin("test"))
                implementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.10.2")
            }
        }
    }
}
