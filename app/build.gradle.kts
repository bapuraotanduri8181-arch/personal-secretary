plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.tbr.maataplanner"
    compileSdk = 34
    defaultConfig {
        applicationId = "com.tbr.maataplanner"
        minSdk = 26
        targetSdk = 34
        versionCode = 4
        versionName = "1.3"
    }
    signingConfigs {
        // ఒకే key తో sign చేస్తే, కొత్త APK పాతదాని మీద update అవుతుంది (uninstall అవసరం లేదు)
        getByName("debug") {
            storeFile = rootProject.file("maata-debug.keystore")
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
    }
    buildTypes {
        getByName("debug") { signingConfig = signingConfigs.getByName("debug") }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}
