pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}
dependencyResolutionManagement {
    repositories {
        google()
        mavenCentral()
    }
}

rootProject.name = "webfon-android"
include(":webfon")
// The sample app stays in Webfon's own repository: the public mirror has the library alone.
if (file("example").exists()) include(":example")
