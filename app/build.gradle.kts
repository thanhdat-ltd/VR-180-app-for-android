plugins {
    id("com.android.application")
}

android {
    namespace = "com.example.vr180player"
    compileSdk = 37

    defaultConfig {
        applicationId = "com.example.vr180player"
        minSdk = 30
        targetSdk = 36
        versionCode = 1
        versionName = "0.1"
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    implementation("androidx.media3:media3-exoplayer:1.11.1")
}
