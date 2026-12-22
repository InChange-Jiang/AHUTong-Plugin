import ahup.AhupAbiCheckTask
import ahup.AhupHostLibraryRulesTask
import ahup.AhupKeyTask
import ahup.AhupPackTask
import ahup.AhupSplitStdlibTask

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
            // The third file is generated: host-provided classes as `-libraryjars`, so R8 keeps every
            // method that implements/overrides them (see AhupHostLibraryRulesTask).
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
                layout.buildDirectory.file("ahup/host-library.pro").get().asFile
            )
        }
    }
    lint { abortOnError = false; checkReleaseBuilds = false }
    packaging { resources.excludes += "/META-INF/{AL2.0,LGPL2.1}" }
}

/*
 * Two kinds of libraries:
 *
 * 1. HOST-PROVIDED (compileOnly): the host hands objects of these classes to the plugin through the
 *    View tree (lifecycle / savedstate / activity) or names them in its public signatures
 *    (kotlinx.serialization, parts of the Kotlin stdlib). There is exactly one copy at run time — the
 *    host's — so a plugin must never package them; compileOnly keeps them on the compiler and R8
 *    classpath without packaging.
 * 2. EVERYTHING ELSE (implementation): Compose, coroutines, Coil, OkHttp, your own libraries... are
 *    packaged into plugin.apk and shrunk by R8 like in a normal app. Use any library and version you
 *    like; only the host-provided list above is a contract.
 *
 * Versions of the host-provided libraries come from the platform BOM (com.ahu.ahutong:plugin-platform),
 * which mirrors what the host ships. The Kotlin stdlib is split by buildSrc: the host-owned classes go
 * to (1), the rest to (2).
 */
val HOST_PROVIDED = listOf(
    "androidx.lifecycle" to "lifecycle-common", "androidx.lifecycle" to "lifecycle-runtime",
    "androidx.lifecycle" to "lifecycle-runtime-ktx", "androidx.lifecycle" to "lifecycle-viewmodel",
    "androidx.lifecycle" to "lifecycle-viewmodel-ktx", "androidx.lifecycle" to "lifecycle-viewmodel-savedstate",
    "androidx.savedstate" to "savedstate", "androidx.savedstate" to "savedstate-ktx",
    "androidx.activity" to "activity", "androidx.activity" to "activity-ktx",
    "org.jetbrains.kotlinx" to "kotlinx-serialization-core",
)
// Same groups, not needed at compile time but never packaged either: lifecycle belongs to the host as a
// whole (only the Compose glue in those groups — *-compose — is the plugin's).
val HOST_GROUP_ONLY = listOf(
    "androidx.lifecycle" to "lifecycle-process", "androidx.lifecycle" to "lifecycle-service",
    "androidx.lifecycle" to "lifecycle-livedata", "androidx.lifecycle" to "lifecycle-livedata-core",
    "androidx.lifecycle" to "lifecycle-livedata-core-ktx", "androidx.lifecycle" to "lifecycle-reactivestreams",
    "androidx.lifecycle" to "lifecycle-common-java8", "androidx.lifecycle" to "lifecycle-common-jvm",
)
val PLATFORM = "com.ahu.ahutong:plugin-platform:1.0.1"

configurations.configureEach {
    if (name in setOf("implementation", "api", "runtimeOnly")) {
        // Keep host-provided artifacts out of plugin.apk even when another library pulls them in.
        (HOST_PROVIDED + HOST_GROUP_ONLY).forEach { (group, module) -> exclude(group = group, module = module) }
        listOf("kotlin-stdlib", "kotlin-stdlib-common", "kotlin-stdlib-jdk7", "kotlin-stdlib-jdk8")
            .forEach { exclude(group = "org.jetbrains.kotlin", module = it) }
    }
}

val stdlibOnly: Configuration by configurations.creating {
    isTransitive = false
    isCanBeConsumed = false
    isCanBeResolved = true
    attributes {
        attribute(Usage.USAGE_ATTRIBUTE, objects.named(Usage.JAVA_RUNTIME))
        attribute(Category.CATEGORY_ATTRIBUTE, objects.named(Category.LIBRARY))
        attribute(TargetJvmEnvironment.TARGET_JVM_ENVIRONMENT_ATTRIBUTE, objects.named(TargetJvmEnvironment.STANDARD_JVM))
    }
}

val splitStdlib by tasks.registering(AhupSplitStdlibTask::class) {
    stdlibJar.set(layout.file(stdlibOnly.elements.map { it.single().asFile }))
    bundledJar.set(layout.buildDirectory.file("stdlib/bundled.jar"))
    hostOwnedJar.set(layout.buildDirectory.file("stdlib/host-owned.jar"))
}

// R8 must see the host-provided classes as library jars, otherwise it drops the methods that implement
// them (AbstractMethodError at runtime). The rules file is generated before minification.
val hostLibs: Configuration by configurations.creating {
    isCanBeConsumed = false
    isCanBeResolved = true
    attributes {
        attribute(Usage.USAGE_ATTRIBUTE, objects.named(Usage.JAVA_API))
        attribute(Category.CATEGORY_ATTRIBUTE, objects.named(Category.LIBRARY))
        attribute(TargetJvmEnvironment.TARGET_JVM_ENVIRONMENT_ATTRIBUTE, objects.named(TargetJvmEnvironment.ANDROID))
    }
    // the stdlib pieces come from the split jars, never as a whole stdlib on R8's library path
    exclude(group = "org.jetbrains.kotlin")
    // coroutines are the plugin's own program classes; only their host-side callers are library here
    exclude(group = "org.jetbrains.kotlinx", module = "kotlinx-coroutines-android")
    exclude(group = "org.jetbrains.kotlinx", module = "kotlinx-coroutines-core")
    exclude(group = "org.jetbrains.kotlinx", module = "kotlinx-coroutines-core-jvm")
    exclude(group = "org.jetbrains.kotlinx", module = "kotlinx-coroutines-bom")
}
val hostLibraryRules by tasks.registering(AhupHostLibraryRulesTask::class) {
    hostArtifacts.from(hostLibs)
    moduleNames.set(HOST_PROVIDED.map { it.second })
    hostOwnedStdlib.set(splitStdlib.flatMap { it.hostOwnedJar })
    extractedDir.set(layout.buildDirectory.dir("ahup/host-libs"))
    rulesFile.set(layout.buildDirectory.file("ahup/host-library.pro"))
}
tasks.matching { it.name == "minifyReleaseWithR8" }.configureEach { dependsOn(hostLibraryRules) }

dependencies {
    implementation(platform(PLATFORM))
    compileOnly(platform(PLATFORM))
    stdlibOnly(platform(PLATFORM))
    stdlibOnly("org.jetbrains.kotlin:kotlin-stdlib")
    hostLibs(platform(PLATFORM))
    HOST_PROVIDED.forEach { (group, module) -> hostLibs("$group:$module") }

    compileOnly("com.ahu.ahutong:plugin-api:1.0.0")          // the contract: always the host's copy
    HOST_PROVIDED.forEach { (group, module) -> compileOnly("$group:$module") }
    compileOnly(files(splitStdlib.flatMap { it.hostOwnedJar }))

    implementation(files(splitStdlib.flatMap { it.bundledJar }))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android")
    // Need images? implementation("io.coil-kt:coil-compose") — version comes from the platform.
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
val ahupOutput = layout.buildDirectory.file("ahup/$ahupId-$ahupVersion.ahup")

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
    outputFile.set(ahupOutput)
}

// Resolves every reference the packaged plugin makes into the host. Run it before shipping, against the
// released APK:   gradlew ahupAbiCheck -Pahup.hostApk=/path/to/ahutong-release.apk
val hostApkProperty = providers.gradleProperty("ahup.hostApk")
tasks.register<AhupAbiCheckTask>("ahupAbiCheck") {
    dependsOn("ahupPackage")
    ahupFile.set(ahupOutput)
    hostApk.set(hostApkProperty.map { layout.projectDirectory.file(it) })
    reportFile.set(layout.buildDirectory.file("ahup/abi-report.txt"))
}
