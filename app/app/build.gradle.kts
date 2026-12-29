import com.android.build.gradle.internal.api.BaseVariantOutputImpl

import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

fun androidVersionCode(name: String): Int {
    val pattern = Regex("""(0|[1-9][0-9]{0,2})\.(0|[1-9][0-9]?)\.(0|[1-9][0-9]?)(?:-(alpha|beta|rc)\.([1-9][0-9]?))?""")
    val (major, minor, patch, channel, sequence) = pattern.matchEntire(name)?.destructured
        ?: error("Invalid version '$name'. Expected X.Y.Z or X.Y.Z-(alpha|beta|rc).N")
    val stage = when (channel) {
        "alpha" -> 100
        "beta" -> 200
        "rc" -> 300
        else -> 400
    }
    // Reserve two decimal digits each for minor, patch and the prerelease sequence.
    val base = (major.toLong() * 100 + minor.toInt()) * 100 + patch.toInt()
    val code = base * 1000 + stage + (sequence.toIntOrNull() ?: 0)
    require(code <= 2_100_000_000) { "Version '$name' exceeds Android's versionCode limit" }
    return code.toInt()
}

val appVersion = providers.gradleProperty("versionName")
    .orElse(providers.environmentVariable("VERSION_NAME"))
    .orElse(providers.fileContents(rootProject.layout.projectDirectory.file("../VERSION")).asText.map { it.trim() })
    .get()
val appVersionCode = androidVersionCode(appVersion)
val requestedCode = providers.gradleProperty("versionCode")
    .orElse(providers.environmentVariable("VERSION_CODE")).orNull
require(requestedCode == null || requestedCode.toIntOrNull() == appVersionCode) {
    "Version $appVersion requires versionCode $appVersionCode, got $requestedCode"
}

val signingPropertiesFile = rootProject.file("signing.properties")
val signingProperties = Properties()

if (signingPropertiesFile.exists()) {
    signingPropertiesFile.inputStream().use(signingProperties::load)
}

android {
    namespace = "com.lead.remoteassist"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.lead.remoteassist"
        minSdk = 26
        targetSdk = 36
        versionCode = appVersionCode
        versionName = appVersion
    }

    signingConfigs {
        create("release") {
            val storeFilePath = signingProperties.getProperty("storeFile")

            if (!storeFilePath.isNullOrBlank()) {
                storeFile = rootProject.file(storeFilePath)
            }

            storePassword = signingProperties.getProperty("storePassword")
            keyAlias = signingProperties.getProperty("keyAlias")
            keyPassword = signingProperties.getProperty("keyPassword")
        }
    }

    buildTypes {
        debug {
            ndk { abiFilters += setOf("x86_64", "arm64-v8a", "armeabi-v7a") }
        }

        release {
            ndk { abiFilters += setOf("arm64-v8a", "armeabi-v7a") }
            if (signingPropertiesFile.exists()) {
                signingConfig = signingConfigs.getByName("release")
            }

            isMinifyEnabled = true
            isShrinkResources = true

            proguardFile(getDefaultProguardFile("proguard-android-optimize.txt"))
            proguardFile(rootProject.file("proguard-rules.pro"))
        }
    }

    buildFeatures {
        compose = true
    }

    kotlin {
        jvmToolchain(17)
    }

    applicationVariants.all {
        val archiveName = providers
            .gradleProperty("archiveName")
            .getOrElse(rootProject.name)
        val packageFileName = "${archiveName}-${defaultConfig.versionName}"

        outputs.all {
            (this as BaseVariantOutputImpl).outputFileName = "$packageFileName.apk"
        }
    }
}

dependencies {
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20250517")
    implementation("androidx.activity:activity-compose:1.11.0")
    implementation("androidx.core:core-ktx:1.17.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.10.0")
    implementation("androidx.navigationevent:navigationevent-compose-android:1.0.2")
    implementation("org.jetbrains.compose.foundation:foundation:1.10.3")
    implementation("top.yukonga.miuix.kmp:miuix-android:0.8.8")
    implementation("top.yukonga.miuix.kmp:miuix-icons:0.8.8")
    implementation("com.journeyapps:zxing-android-embedded:4.3.0")
    implementation("com.google.zxing:core:3.6.0")
    implementation(files("../../core/lead.aar"))
    implementation("io.github.webrtc-sdk:android:144.7559.05")
}
