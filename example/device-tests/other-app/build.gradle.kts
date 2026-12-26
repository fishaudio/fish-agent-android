// Not part of the example. The device tests install it beside the example
// app, to show that another app on the phone cannot send the example its
// scripted commands (see smoke.test.mjs).
plugins {
    id("com.android.application")
}

android {
    namespace = "com.fishaudio.agent.example.otherapp"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.fishaudio.agent.example.otherapp"
        minSdk = 24
        targetSdk = 36
        versionCode = 1
        versionName = "1.0"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}
