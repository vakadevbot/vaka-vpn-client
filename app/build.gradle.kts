plugins { alias(libs.plugins.android.application) }

android {
    namespace = "com.velnovgr.vpn"
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    defaultConfig {
        applicationId = "com.velnovgr.vpn"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        minSdk = 26
        targetSdk = 35
        versionCode = 1
        versionName = "0.1.0"
        buildConfigField("String", "PANEL_ORIGIN", "\"https://internet.velnovgr.com\"")
    }
    buildTypes { debug { applicationIdSuffix = ".debug" } }
    buildFeatures { buildConfig = true }
}
dependencies {
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    androidTestImplementation("androidx.test:runner:1.6.2")
    implementation(project(":tunnel"))
    implementation("androidx.core:core:1.13.1")
}
