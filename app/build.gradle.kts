plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}
android {
    namespace = "io.github.myapp.builder"
    compileSdk = 36
    defaultConfig {
        applicationId = "io.github.myapp.builder"
        minSdk = 24
        targetSdk = 36
        versionCode = 3
        versionName = "1.0"
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}
