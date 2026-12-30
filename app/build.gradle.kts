import java.util.Properties
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

// Release builds are signed when this file exists (storeFile, storePassword, keyAlias,
// keyPassword). Without it the release APK is built unsigned.
val signingFile = File(System.getProperty("user.home"), ".ringoff-android/signing.properties")

android {
    namespace = "io.github.ginettereno.ringoff"
    compileSdk = 35

    defaultConfig {
        applicationId = "io.github.ginettereno.ringoff"
        minSdk = 26
        targetSdk = 35
        versionCode = 3
        versionName = "0.2.1"
    }

    signingConfigs {
        if (signingFile.isFile) {
            create("release") {
                val props = Properties().apply { signingFile.inputStream().use { load(it) } }
                val store = props.getProperty("storeFile").replaceFirst(Regex("^~(?=/)"), System.getProperty("user.home"))
                storeFile = signingFile.parentFile.resolve(store)
                storePassword = props.getProperty("storePassword")
                keyAlias = props.getProperty("keyAlias")
                keyPassword = props.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.findByName("release")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    packaging {
        resources.excludes += "/META-INF/{AL2.0,LGPL2.1}"
        // Shipped stripped by Compose; without an NDK, AGP would only warn that it can't strip it again.
        jniLibs.keepDebugSymbols += "**/libandroidx.graphics.path.so"
    }

    // No dependency metadata blob in the APK: it is only readable by Google Play.
    dependenciesInfo {
        includeInApk = false
        includeInBundle = false
    }
}

kotlin {
    compilerOptions {
        jvmTarget = JvmTarget.JVM_17
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.material3)
    implementation(libs.compose.material.icons)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.okhttp)
    implementation(libs.media3.exoplayer)
    implementation(libs.media3.ui)
    implementation(libs.media3.datasource.okhttp)
    implementation(libs.firebase.messaging)

    testImplementation(libs.junit)
}
