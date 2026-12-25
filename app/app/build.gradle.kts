import com.android.build.gradle.internal.api.BaseVariantOutputImpl

import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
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
        versionCode = providers.gradleProperty("versionCode")
            .orElse(providers.environmentVariable("VERSION_CODE"))
            .getOrElse("1")
            .toInt()
        versionName = providers.gradleProperty("versionName")
            .orElse(providers.environmentVariable("VERSION_NAME"))
            .getOrElse("1.0")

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
