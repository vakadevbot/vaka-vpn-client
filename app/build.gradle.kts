import groovy.json.JsonSlurper

plugins { alias(libs.plugins.android.application) }

val channel = JsonSlurper().parse(rootProject.file("channel.json")) as Map<*, *>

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
        versionCode = 2
        versionName = "0.1.1"
        buildConfigField("String", "PANEL_ORIGIN", "\"" + channel["origin"] + "\"")
        buildConfigField("long", "PANEL_REVISION", channel["revision"].toString() + "L")
    }
    buildTypes { debug { applicationIdSuffix = ".debug" } }
    buildFeatures { buildConfig = true }
}
dependencies {
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    androidTestImplementation("androidx.test:runner:1.6.2")
    implementation(project(":vpn-api"))
    implementation(project(":amnezia-adapter"))
    implementation("androidx.core:core:1.13.1")
}
