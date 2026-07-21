plugins {
    id("com.android.application")
}

android {
    namespace = "io.github.hypnos.decimalbattery"
    compileSdk = 35

    defaultConfig {
        applicationId = "io.github.hypnos.decimalbattery"
        minSdk = 30
        targetSdk = 35
        versionCode = 6
        versionName = "3.1.0"
    }

    signingConfigs {
        getByName("debug") {
            // Public development key for repeatable GitHub Actions test APK upgrades.
            // Never use this key for a production store release.
            storeFile = file("dev-debug.keystore")
            storePassword = "decimalbattery"
            keyAlias = "decimalbattery-dev"
            keyPassword = "decimalbattery"
        }
    }

    buildTypes {
        debug {
            signingConfig = signingConfigs.getByName("debug")
        }
        release {
            isMinifyEnabled = false
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    compileOnly("io.github.kyuubiran.ezxhelper:xposed-api-82:3.0.0-preview4")
}
