import ahup.AhupKeyTask
import ahup.AhupPackTask

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "com.example.helloplugin"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.example.helloplugin"
        minSdk = 26
        targetSdk = 36
        versionCode = 1
        versionName = "1.0.0"
        ndk { abiFilters += listOf("arm64-v8a") }
    }
    buildFeatures { compose = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
    kotlinOptions { jvmTarget = "11" }
    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }
    lint { abortOnError = false; checkReleaseBuilds = false }
    packaging { resources.excludes += "/META-INF/{AL2.0,LGPL2.1}" }
}

// EVERYTHING is compileOnly: the plugin runs against the HOST's copies at runtime.
// Packaging any of these would create a second set of classes and break the plugin
// (lambda Function2 / Compose view-tree tags / androidx internal types).
dependencies {
    compileOnly(platform("com.ahu.ahutong:plugin-platform:1.0.0"))
    compileOnly("com.ahu.ahutong:plugin-api:1.0.0")
    compileOnly(kotlin("stdlib"))
    compileOnly("androidx.compose.ui:ui")
    compileOnly("androidx.compose.foundation:foundation")
    compileOnly("androidx.compose.material3:material3")
    compileOnly("org.jetbrains.kotlinx:kotlinx-coroutines-android")
}

// Package metadata comes from plugin/ahup.json only -- one place to edit.
val ahupMetaText = file("ahup.json").readText(Charsets.UTF_8)
fun ahupField(name: String): String {
    val marker = "\"" + name + "\""
    val at = ahupMetaText.indexOf(marker)
    require(at >= 0) { "ahup.json is missing field: " + name }
    val colon = ahupMetaText.indexOf(':', at + marker.length)
    val start = ahupMetaText.indexOf('"', colon + 1)
    val end = ahupMetaText.indexOf('"', start + 1)
    return ahupMetaText.substring(start + 1, end)
}
val ahupId = ahupField("id")
val ahupVersion = ahupField("version")
val ahupKeyPass = providers.gradleProperty("ahup.keyPass").orElse("ahup-dev")
val ahupKeystore = file("${System.getProperty("user.home")}/.ahup/keys/$ahupId.p12")

val ahupKey = tasks.register<AhupKeyTask>("ahupKey") {
    pluginId.set(ahupId)
    storePass.set(ahupKeyPass)
    keystoreFile.set(ahupKeystore)
}

tasks.register<AhupPackTask>("ahupPackage") {
    dependsOn("assembleRelease", ahupKey)
    apkFile.set(layout.buildDirectory.file("outputs/apk/release/plugin-release-unsigned.apk"))
    iconFile.set(file("icon.png"))
    metaFile.set(file("ahup.json"))
    keystoreFile.set(ahupKeystore)
    storePass.set(ahupKeyPass)
    outputFile.set(layout.buildDirectory.file("ahup/$ahupId-$ahupVersion.ahup"))
}
