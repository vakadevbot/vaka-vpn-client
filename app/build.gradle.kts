plugins { alias(libs.plugins.android.application) }

android {
    namespace = "com.velnovgr.vpn"
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    defaultConfig {
        applicationId = "com.velnovgr.vpn"
        minSdk = 26
        targetSdk = 35
        versionCode = 1
        versionName = "0.1.0"
        buildConfigField("String", "PANEL_ORIGIN", "\"https://internet.velnovgr.com\"")
    }
    buildFeatures { buildConfig = true }
}
dependencies {
    implementation(project(":tunnel"))
    implementation("androidx.core:core:1.13.1")
}
