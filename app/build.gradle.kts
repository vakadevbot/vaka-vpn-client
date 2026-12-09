import groovy.json.JsonSlurper

plugins { alias(libs.plugins.android.application) }

val channel = JsonSlurper().parse(rootProject.file("channel.json")) as Map<*, *>

val clientVersion = providers.exec {
    workingDir = rootDir
    commandLine(if (System.getProperty("os.name").startsWith("Windows")) "python" else "python3", "scripts/client-version.py")
}.standardOutput.asText.get().trim()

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
        versionCode = 1 + clientVersion.substringAfterLast('.').toInt()
        versionName = clientVersion
        buildConfigField("String", "PANEL_ORIGIN", "\"" + channel["origin"] + "\"")
        buildConfigField("long", "PANEL_REVISION", channel["revision"].toString() + "L")
    }
    sourceSets["main"].jniLibs.srcDir(layout.buildDirectory.dir("trafficNative"))
    packaging { jniLibs.useLegacyPackaging = true }
    buildTypes { debug { applicationIdSuffix = ".debug" } }
    buildFeatures { buildConfig = true }
}
dependencies {
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    androidTestImplementation("androidx.test:runner:1.6.2")
    implementation(project(":vpn-api"))
    implementation(project(":amnezia-adapter"))
    implementation("androidx.swiperefreshlayout:swiperefreshlayout:1.1.0")
    implementation("androidx.core:core:1.13.1")
}
