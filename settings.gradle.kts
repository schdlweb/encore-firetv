pluginManagement {
    repositories { google(); mavenCentral(); gradlePluginPortal() }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories { google(); mavenCentral() }
}
rootProject.name = "EncoreTV"
include(":app")
// Kotlin doesn't make its own working folder (see gradle.properties).
file(".kotlin.nosync/sessions").mkdirs()
