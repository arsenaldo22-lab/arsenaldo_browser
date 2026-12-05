plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

val appVersionName = "0.7.2"

android {
    namespace = "com.arsenaldo.browser"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.arsenaldo.browser"
        minSdk = 28
        targetSdk = 35
        versionCode = 12
        versionName = appVersionName
    }
    // Ключ подписи берётся из переменных окружения (GitHub Secrets).
    // Если их нет (локальная сборка), используется обычный debug-ключ.
    val keystoreFile: String? = System.getenv("KEYSTORE_FILE")
    signingConfigs {
        if (!keystoreFile.isNullOrEmpty()) {
            create("arsenaldo") {
                storeFile = file(keystoreFile)
                storePassword = System.getenv("KEYSTORE_PASSWORD")
                keyAlias = System.getenv("KEY_ALIAS")
                keyPassword = System.getenv("KEY_PASSWORD")
            }
        }
    }
    buildTypes {
        debug {
            signingConfig = signingConfigs.findByName("arsenaldo") ?: signingConfigs.getByName("debug")
        }
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.findByName("arsenaldo") ?: signingConfigs.getByName("debug")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }

    // Имя APK: arsenaldo_browser_<версия>.apk
    applicationVariants.all {
        outputs.all {
            (this as com.android.build.gradle.internal.api.BaseVariantOutputImpl).outputFileName =
                "arsenaldo_browser_${appVersionName}.apk"
        }
    }
}

dependencies {
    implementation("androidx.webkit:webkit:1.12.1")
}
