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
// Packaging any of these would create a second set of classes and break the plugin.
dependencies {
    compileOnly(platform("com.ahu.ahutong:plugin-platform:1.0.0"))
    compileOnly("com.ahu.ahutong:plugin-api:1.0.0")
    compileOnly(kotlin("stdlib"))
    compileOnly("androidx.compose.ui:ui")
    compileOnly("androidx.compose.foundation:foundation")
    compileOnly("androidx.compose.material3:material3")
}

val ahupMetaText = file("ahup.json").readText(Charsets.UTF_8)
fun ahupField(name: String): String =
    Regex("\\\"" + name + "\\\"\s*:\s*\\\"([^\\\"]+)\\\"").find(ahupMetaText)!!.groupValues[1]

val ahupId = ahupField("id")
val ahupVersion = ahupField("version")

tasks.register<AhupPackTask>("ahupPackage") {
    dependsOn("assembleRelease")
    apkFile.set(layout.buildDirectory.file("outputs/apk/release/plugin-release-unsigned.apk"))
    iconFile.set(file("icon.png"))
    metaFile.set(file("ahup.json"))
    keystoreFile.set(file("${System.getProperty("user.home")}/.ahup/keys/$ahupId.p12"))
    storePass.set(providers.gradleProperty("ahup.keyPass").orElse("ahup-dev"))
    outputFile.set(layout.buildDirectory.file("ahup/$ahupId-$ahupVersion.ahup"))
}
