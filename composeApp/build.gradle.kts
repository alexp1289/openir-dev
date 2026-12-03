import org.jetbrains.compose.desktop.application.dsl.TargetFormat

plugins {
    alias(libs.plugins.kotlinMultiplatform)
    alias(libs.plugins.kotlinCompose)
    alias(libs.plugins.composeMultiplatform)
}


kotlin {
    jvmToolchain(21)
    jvm("desktop")

    sourceSets {
        commonMain.dependencies {
            implementation(compose.runtime)
            implementation(compose.foundation)
            implementation(compose.material3)
            implementation(compose.ui)
            implementation(libs.coroutines.core)
            implementation(libs.datetime)
            implementation(libs.multiplatform.settings)
        }
        commonTest.dependencies {
            implementation(kotlin("test"))
        }
        val desktopMain by getting {
            dependencies {
                implementation(compose.desktop.currentOs)
                implementation(libs.coroutines.swing)
                implementation(libs.usb4java)
                implementation(libs.filekit.core)
                // MP4 / H.264 recording on Windows + Linux (FFmpeg natives for those two platforms only).
                implementation(libs.javacv)
                implementation("org.bytedeco:ffmpeg:${libs.versions.ffmpeg.get()}:linux-x86_64")
                implementation("org.bytedeco:ffmpeg:${libs.versions.ffmpeg.get()}:windows-x86_64")
                implementation("org.bytedeco:javacpp:${libs.versions.javacv.get()}:linux-x86_64")
                implementation("org.bytedeco:javacpp:${libs.versions.javacv.get()}:windows-x86_64")
            }
        }
    }
}

compose.desktop {
    application {
        mainClass = "com.openirstudio.MainKt"
        nativeDistributions {
            targetFormats(TargetFormat.Msi, TargetFormat.Exe, TargetFormat.Deb)
            includeAllModules = true
            packageName = "OpenIRStudio"
            packageVersion = "1.0.0"
            description = "Open, offline thermal imaging studio"
            vendor = "Open IR Studio"
            licenseFile.set(rootProject.file("LICENSE"))
            // Drop wdi-simple.exe (libwdi) into packaging/resources/windows/ and the Windows build bundles it for 1-click WinUSB binding.
            appResourcesRootDir.set(rootProject.layout.projectDirectory.dir("packaging/resources"))
            windows { menuGroup = "Open IR Studio"; upgradeUuid = "6f1f1c8a-5d3c-4f0e-9a52-0c7a5d6b1e21" }
            linux { debMaintainer = "openir@example.invalid" }
        }
    }
}
