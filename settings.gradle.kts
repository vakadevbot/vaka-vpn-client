pluginManagement { repositories { google(); mavenCentral(); gradlePluginPortal() } }
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories { google(); mavenCentral() }
}
plugins { id("com.android.settings") version "8.13.0" }
rootProject.name = "vpn-panel-android"
include(":app", ":vpn-api", ":amnezia-adapter", ":tunnel")
project(":tunnel").projectDir = file("engine/tunnel")
configure<com.android.build.api.dsl.SettingsExtension> {
    compileSdk = 36
    buildToolsVersion = "36.0.0"
    minSdk = 26
    ndkVersion = "26.1.10909125"
}
