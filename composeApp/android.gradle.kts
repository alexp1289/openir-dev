// Applied only when an Android SDK is available (see root build.gradle.kts).
import com.android.build.api.dsl.ApplicationExtension
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.dsl.KotlinMultiplatformExtension

apply(plugin = "com.android.application")

extensions.configure<KotlinMultiplatformExtension> {
    androidTarget { compilerOptions { jvmTarget.set(JvmTarget.JVM_17) } }
    sourceSets.getByName("androidMain").dependencies {
        implementation("androidx.activity:activity-compose:1.9.3")
        implementation("androidx.documentfile:documentfile:1.0.1")
        implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    }
}

extensions.configure<ApplicationExtension> {
    namespace = "com.openirstudio"
    compileSdk = 35
    defaultConfig {
        applicationId = "com.openirstudio"
        minSdk = 26
        targetSdk = 35
        versionCode = 1
        versionName = "0.1.0"
    }
    sourceSets.getByName("main").manifest.srcFile("src/androidMain/AndroidManifest.xml")
    sourceSets.getByName("main").res.srcDirs("src/androidMain/res")
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildTypes { getByName("release") { isMinifyEnabled = false } }
    packaging { resources { excludes += "/META-INF/{AL2.0,LGPL2.1}" } }
}
