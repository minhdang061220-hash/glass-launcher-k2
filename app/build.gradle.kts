plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.example.glasslauncher"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.example.glasslauncher"
        minSdk = 26          // Android 8.0+ (KEY2 chạy 8.1 = API 27)
        targetSdk = 27
        versionCode = 1
        versionName = "1.0"
    }
    buildTypes {
        release { isMinifyEnabled = false }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    lint { abortOnError = false; checkReleaseBuilds = false }
}

dependencies {
    implementation("androidx.viewpager:viewpager:1.0.0")
}
