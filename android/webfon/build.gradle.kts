import org.jetbrains.kotlin.gradle.dsl.KotlinVersion

plugins {
    id("com.android.library")
    `maven-publish`
}

group = "io.webfon"

android {
    namespace = "io.webfon.sdk"
    compileSdk = 36

    defaultConfig {
        minSdk = 24
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
    publishing {
        singleVariant("release") { withSourcesJar() }
    }
}

kotlin {
    compilerOptions {
        // An app's Kotlin reads a library at most one version ahead of its own.
        languageVersion = KotlinVersion.KOTLIN_2_0
        apiVersion = KotlinVersion.KOTLIN_2_0
    }
    coreLibrariesVersion = "2.0.21"   // the app gets this one with the library: a newer one would not compile there
}

// `io.webfon:sdk`, into the Maven repository at -PmavenRepo, as -Pversion (release.yml).
publishing {
    publications.register<MavenPublication>("release") {
        artifactId = "sdk"
        pom.licenses {
            license {
                name = "MIT"
                url = "https://opensource.org/license/mit"
            }
        }
        afterEvaluate { from(components["release"]) }
    }
    repositories.maven(providers.gradleProperty("mavenRepo").orElse("build/maven"))
}

dependencies {
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("androidx.webkit:webkit:1.14.0")
    implementation("androidx.core:core:1.13.1")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")   // Android's is a stub off the device
}
