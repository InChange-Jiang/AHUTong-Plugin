pluginManagement {
    repositories { google(); mavenCentral(); gradlePluginPortal() }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
        // SDK is vendored in this repository so the project builds on any machine
        // without access to the AHUTong host repository.
        maven { url = uri("sdk-repo") }
    }
}
rootProject.name = "ahutong-plugin-template"
include(":plugin")
