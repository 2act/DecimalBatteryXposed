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
        versionCode = 2
        versionName = "2.0.0"
    }

    buildTypes {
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
    compileOnly("de.robv.android.xposed:api:82")
}
