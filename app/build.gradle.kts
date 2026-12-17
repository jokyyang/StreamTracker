import java.util.Properties

import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

val localProps = Properties().apply {
    val f = rootProject.file("local.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}

val javaTarget = (findProperty("javaTarget") as String).toInt()

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.fromTarget(javaTarget.toString()))
    }
}

android {
    namespace = "com.example.kickstreams"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.example.kickstreams"
        minSdk = 26
        targetSdk = 34
        versionCode = 1
        versionName = "1.0"

        buildConfigField("String", "KICK_CLIENT_ID",
            "\"${localProps.getProperty("KICK_CLIENT_ID", "")}\"")
        buildConfigField("String", "KICK_CLIENT_SECRET",
            "\"${localProps.getProperty("KICK_CLIENT_SECRET", "")}\"")
        buildConfigField("String", "TWITCH_CLIENT_ID",
            "\"${localProps.getProperty("TWITCH_CLIENT_ID", "")}\"")
        buildConfigField("String", "TWITCH_CLIENT_SECRET",
            "\"${localProps.getProperty("TWITCH_CLIENT_SECRET", "")}\"")
    }

    buildTypes {
        release { isMinifyEnabled = false }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.toVersion(javaTarget)
        targetCompatibility = JavaVersion.toVersion(javaTarget)
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.6")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.6")
    implementation("androidx.activity:activity-compose:1.9.2")
    implementation("androidx.navigation:navigation-compose:2.8.0")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("io.coil-kt:coil-compose:2.7.0")

    implementation(platform("androidx.compose:compose-bom:2024.09.00"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    debugImplementation("androidx.compose.ui:ui-tooling")
}
