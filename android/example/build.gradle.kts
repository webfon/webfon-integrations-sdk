plugins {
    id("com.android.application")
}

// A provider of Webfon's test environment (webfon.dev), the "Webfon Demo" widget: the native socket opens while its Engage is on.
val providerId = "01a20ee5-c614-78a7-806b-5840c594081a"

android {
    namespace = "io.webfon.example"
    compileSdk = 36

    defaultConfig {
        applicationId = "io.webfon.example"
        minSdk = 24
        targetSdk = 36
        versionCode = 1
        versionName = "1"
        manifestPlaceholders["webfonScheme"] = "webfon-$providerId"
        resValue("string", "provider_id", providerId)
    }
    buildFeatures {
        resValues = true
    }
}

dependencies {
    implementation(project(":webfon"))
}
