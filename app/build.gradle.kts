plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}
android {
    namespace = "com.example.dateswitcher"
    compileSdk = 35
    defaultConfig {
        applicationId = "com.example.dateswitcher"
        minSdk = 26
        targetSdk = 32
        versionCode = 3
        versionName = "2.1.0"
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}
