plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "dev.silas.appstream.spike"
    compileSdk = 34

    defaultConfig {
        applicationId = "dev.silas.appstream.spike"
        minSdk = 29          // MediaProjection works from 21; 29 keeps the FGS paths simple
        targetSdk = 34       // 34 => mediaProjection FGS type is enforced (declared in manifest)
        versionCode = 1
        versionName = "0.1-spike"
    }

    buildTypes {
        release { isMinifyEnabled = false }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}

dependencies {
    implementation("androidx.activity:activity-ktx:1.9.2")
    // NanoHTTPD: tiny embedded HTTP + WebSocket server (serves the page and streams frames)
    implementation("org.nanohttpd:nanohttpd-websocket:2.3.1")
}
