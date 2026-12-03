pluginManagement {
    repositories {
        gradlePluginPortal()
        mavenCentral()
        google()
    }
}
dependencyResolutionManagement {
    repositories {
        mavenCentral()
        google()
    }
}
rootProject.name = "OpenIRStudio"
include(":composeApp")

// The Android target is enabled automatically when an Android SDK is present
// (ANDROID_HOME / ANDROID_SDK_ROOT / local.properties) unless -Popenir.android=false.
val androidEnabled: Boolean = run {
    val forced = providers.gradleProperty("openir.android").orNull
    if (forced != null) forced.toBoolean()
    else System.getenv("ANDROID_HOME") != null || System.getenv("ANDROID_SDK_ROOT") != null ||
        file("local.properties").let { it.exists() && it.readText().contains("sdk.dir") }
}
if (androidEnabled) {
    rootProject.buildFileName = "build.android.gradle.kts"
    project(":composeApp").buildFileName = "build.android.gradle.kts"
}
