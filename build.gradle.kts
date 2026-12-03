// The Android target is enabled automatically when an Android SDK is present
// (ANDROID_HOME / ANDROID_SDK_ROOT / local.properties) unless -Popenir.android=false.
val androidEnabled: Boolean = run {
    val forced = findProperty("openir.android")?.toString()
    if (forced != null) forced.toBoolean()
    else System.getenv("ANDROID_HOME") != null || System.getenv("ANDROID_SDK_ROOT") != null ||
        file("local.properties").let { it.exists() && it.readText().contains("sdk.dir") }
}
extra["androidEnabled"] = androidEnabled

buildscript {
    val androidOn = (findProperty("openir.android")?.toString()?.toBoolean())
        ?: (System.getenv("ANDROID_HOME") != null || System.getenv("ANDROID_SDK_ROOT") != null ||
            file("local.properties").let { it.exists() && it.readText().contains("sdk.dir") })
    if (androidOn) {
        repositories { google(); mavenCentral() }
        dependencies { classpath("com.android.tools.build:gradle:8.7.3") }
    }
}

plugins {
    alias(libs.plugins.kotlinMultiplatform) apply false
    alias(libs.plugins.kotlinCompose) apply false
    alias(libs.plugins.composeMultiplatform) apply false
}
