plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}
android {
    namespace = "dev.mochiplay.android"
    compileSdk = 37
    defaultConfig {
        applicationId = "dev.mochiplay.android"
        minSdk = 23
        targetSdk = 36
        versionCode = 1
        versionName = "0.1.0"
    }
    buildFeatures { compose = true }
    packaging.resources.excludes += setOf("META-INF/AL2.0", "META-INF/LGPL2.1")
}
dependencies {
    implementation(project(":app"))
    implementation(project(":providers:registry"))
    implementation("androidx.activity:activity-compose:1.13.1")
}
