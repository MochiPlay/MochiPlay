plugins {
    kotlin("multiplatform") version "2.4.21" apply false
    kotlin("plugin.serialization") version "2.4.21" apply false
    kotlin("jvm") version "2.4.21" apply false
    id("com.android.application") version "9.4.1" apply false
    id("com.android.kotlin.multiplatform.library") version "9.4.1" apply false
    id("org.jetbrains.compose") version "1.12.2" apply false
    id("com.bitsycore.compose-desktop-native.bridge") version "1.12.2-6" apply false
    id("org.jetbrains.kotlin.plugin.compose") version "2.4.21" apply false
}

allprojects {
    group = "dev.mochiplay"
    version = "0.1.0"
}
