plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.arsenaldo.browser"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.arsenaldo.browser"
        minSdk = 28
        targetSdk = 35
        versionCode = 8
        versionName = "0.6.0"
    }
    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("debug")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}
