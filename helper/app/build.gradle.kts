import java.text.SimpleDateFormat
import java.util.Date
import java.util.TimeZone

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// A build tag logged at startup so you can tell which APK you're actually running.
val buildTag: String = SimpleDateFormat("MMdd-HHmm'Z'").apply {
    timeZone = TimeZone.getTimeZone("UTC")
}.format(Date())

// This module is NOT installed as an app. It is built as an APK whose classes.dex is run
// via `app_process` under the shell user (like scrcpy's server). The VirtualDeviceManager
// APIs it uses are public since API 34; the CREATE_VIRTUAL_DEVICE permission that gates
// them is held by the shell uid (verified on-device), not by this APK's own uid.
android {
    namespace = "dev.silas.appstream.helper"
    compileSdk = 35

    defaultConfig {
        applicationId = "dev.silas.appstream.helper"
        minSdk = 34          // VirtualDeviceManager device/display/input APIs land in 34
        targetSdk = 35
        versionCode = 1
        versionName = "0.1-helper"
        buildConfigField("String", "BUILD_TAG", "\"$buildTag\"")
    }
    buildFeatures { buildConfig = true }
    buildTypes { release { isMinifyEnabled = false } }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}

dependencies {
    implementation("org.nanohttpd:nanohttpd-websocket:2.3.1")
    // On-device adb client (wireless debugging) so the app can self-start the shell-uid engine.
    implementation("com.github.MuntashirAkon:libadb-android:3.1.1")
    implementation("org.conscrypt:conscrypt-android:2.5.3")
    // Self-signed X.509 cert for the adb TLS identity. Match libadb's bcprov (jdk15to18:1.81)
    // to avoid duplicate BouncyCastle classes.
    implementation("org.bouncycastle:bcpkix-jdk15to18:1.81")
}
