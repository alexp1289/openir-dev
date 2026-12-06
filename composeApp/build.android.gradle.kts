import org.jetbrains.compose.desktop.application.dsl.TargetFormat

plugins {
    alias(libs.plugins.kotlinMultiplatform)
    alias(libs.plugins.kotlinCompose)
    alias(libs.plugins.composeMultiplatform)
    alias(libs.plugins.androidApplication)
}


kotlin {
    jvmToolchain(21)
    jvm("desktop")
    androidTarget { compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }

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
            implementation(libs.multiplatform.settings.test)
        }
        androidMain.dependencies {
            implementation("androidx.activity:activity-compose:1.9.3")
            implementation("androidx.documentfile:documentfile:1.0.1")
            implementation("androidx.core:core-splashscreen:1.0.1")
            implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
        }
        val desktopMain by getting {
            dependencies {
                implementation(compose.desktop.currentOs)
                implementation(libs.coroutines.swing)
                // usb4java's POM drags in 32-bit libusb natives (linux-x86, win32-x86, linux-arm): exclude them and
                // add back only the 64-bit Windows/Linux (x86_64) ones. OpenIR is 64-bit only.
                implementation("org.usb4java:usb4java:${libs.versions.usb4java.get()}") { exclude(group = "org.usb4java", module = "libusb4java") }
                implementation("org.usb4java:libusb4java:${libs.versions.usb4java.get()}")
                implementation("org.usb4java:libusb4java:${libs.versions.usb4java.get()}:linux-x86-64")
                implementation("org.usb4java:libusb4java:${libs.versions.usb4java.get()}:win32-x86-64")
                implementation(libs.filekit.core)
                // MP4 recording on Windows + Linux. LGPL-only FFmpeg natives (no "-gpl" classifier => no libx264); H.264 = libopenh264, MJPEG fallback.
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
        mainClass = "com.openir.MainKt"
        // Hardware GPU only: no Skiko software rasteriser fallback (also enforced in HardwareGuard at startup).
        jvmArgs += "-Dskiko.fallbackToSoftware=false"
        nativeDistributions {
            targetFormats(TargetFormat.Msi, TargetFormat.Exe, TargetFormat.Deb)
            includeAllModules = true
            // 64-bit only: jpackage builds for the host JDK architecture, which the guard below requires to be x86_64 / aarch64.
            packageName = "OpenIR"
            packageVersion = openirVersion
            description = "Open, offline thermal imaging app"
            vendor = "OpenIR"
            licenseFile.set(rootProject.file("LICENSE"))
            // Drop wdi-simple.exe (libwdi) into packaging/resources/windows/ and the Windows build bundles it for 1-click WinUSB binding.
            appResourcesRootDir.set(rootProject.layout.projectDirectory.dir("packaging/resources"))
            windows { menuGroup = "OpenIR"; upgradeUuid = "6f1f1c8a-5d3c-4f0e-9a52-0c7a5d6b1e21" }
            linux { debMaintainer = "openir@example.invalid" }
        }
    }
}

android {
    namespace = "com.openir"
    compileSdk = 35
    defaultConfig {
        applicationId = "com.openir"
        minSdk = 31
        targetSdk = 35
        versionCode = 1
        versionName = openirVersion
        ndk {
            // 64-bit only: keeps the APK lean (no armeabi-v7a / x86) while covering modern phones, tablets and emulators.
            abiFilters += listOf("arm64-v8a", "x86_64")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    lint { abortOnError = false }
    buildTypes { getByName("release") { isMinifyEnabled = false } }
    packaging { resources { excludes += "/META-INF/{AL2.0,LGPL2.1}" } }
}

// --- Licensing guard + legal files for packages ---------------------------------------------------------
// FFmpeg must stay the LGPL-only Bytedeco build (never the "-gpl" classifier, which bundles libx264).
// H.264 is encoded with libopenh264 (BSD-2-Clause) that is built into that LGPL build; see THIRD_PARTY_NOTICES.md.
val verifyNoGplNatives by tasks.registering {
    group = "verification"
    description = "Fails if any GPL FFmpeg/x264 artifact is on the desktop runtime classpath."
    val cp = configurations.matching { it.name == "desktopRuntimeClasspath" }
    doLast {
        val bad = cp.flatMap { it.resolvedConfiguration.lenientConfiguration.artifacts }
            .map { it.file.name }.filter { n -> n.contains("-gpl", true) || n.contains("x264", true) }
        check(bad.isEmpty()) { "GPL native artifacts are not allowed: $bad" }
    }
}
tasks.matching { it.name == "check" }.configureEach { dependsOn(verifyNoGplNatives) }

// 64-bit only: no 32-bit native artifacts (x86 / armhf / i386) may be bundled, and the packaging JDK must be 64-bit.
val verify64BitOnly by tasks.registering {
    group = "verification"
    description = "Fails if a 32-bit native artifact is on the desktop runtime classpath or the packaging JDK is 32-bit."
    val cp = configurations.matching { it.name == "desktopRuntimeClasspath" }
    doLast {
        val arch = System.getProperty("os.arch")
        check(arch.contains("64")) { "Packaging JDK must be 64-bit (os.arch=$arch)" }
        val bad = cp.flatMap { it.resolvedConfiguration.lenientConfiguration.artifacts }
            .map { it.file.name }.filter { Regex("(-|_)(x86|i386|i686|armhf|arm)(?!-?64)(\\.|-)").containsMatchIn(it) }
        check(bad.isEmpty()) { "32-bit native artifacts are not allowed: $bad" }
    }
}
tasks.matching { it.name == "check" || it.name.startsWith("package") || it.name.startsWith("createDistributable") }
    .configureEach { dependsOn(verify64BitOnly) }

// Ship LICENSE + THIRD_PARTY_NOTICES.md inside the installers (copied into the app resources dir; git-ignored).
val copyLegalResources by tasks.registering(Copy::class) {
    from(rootProject.file("LICENSE"), rootProject.file("THIRD_PARTY_NOTICES.md"))
    into(rootProject.layout.projectDirectory.dir("packaging/resources/common"))
}
tasks.matching { it.name.startsWith("prepareAppResources") }.configureEach { dependsOn(copyLegalResources) }

// App version: single source of truth is `openir.version` in gradle.properties; generated into commonMain as AppInfo.VERSION.
val openirVersion = providers.gradleProperty("openir.version").get()
val generateAppInfo by tasks.registering {
    val outDir = layout.buildDirectory.dir("generated/openir/appinfo")
    val version = openirVersion
    inputs.property("version", version)
    outputs.dir(outDir)
    doLast {
        val f = outDir.get().asFile.resolve("com/openir/AppInfo.kt")
        f.parentFile.mkdirs()
        f.writeText("package com.openir\n\n/** Generated from `openir.version` in gradle.properties. */\nobject AppInfo {\n    const val VERSION = \"$version\"\n}\n")
    }
}
kotlin.sourceSets.commonMain { kotlin.srcDir(generateAppInfo.map { it.outputs.files.singleFile }) }

// CI helper: prints only the app version (the same value used for Android versionName and the desktop packages),
// so workflows can name their files OpenIR-<version>.*  ->  VERSION=$(./gradlew -q :composeApp:printVersionName)
val printVersionName by tasks.registering {
    val version = openirVersion
    doLast { println(version) }
}
