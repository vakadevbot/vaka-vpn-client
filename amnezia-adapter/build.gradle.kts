import groovy.json.JsonSlurper

plugins { alias(libs.plugins.android.library) }

val capabilities = JsonSlurper().parse(file("capabilities.json")) as Map<*, *>
android {
    namespace = "com.velnovgr.vpn.amnezia"
    buildFeatures { buildConfig = true }
    defaultConfig {
        buildConfigField("String","FORMAT","\""+capabilities["format"]+"\"")
        buildConfigField("String","VERSIONS","\""+(capabilities["versions"] as List<*>).joinToString(",")+"\"")
    }
}
dependencies {
    implementation(project(":vpn-api"))
    implementation(project(":tunnel"))
}
