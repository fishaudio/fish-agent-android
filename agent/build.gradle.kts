plugins {
    alias(libs.plugins.android.library)
}

// The version lives in gradle.properties at the repository root.
val sdkVersion: String = providers.gradleProperty("VERSION_NAME").get()

group = "com.fishaudio.agent"
version = sdkVersion

android {
    namespace = "com.fishaudio.agent"
    compileSdk = 36

    defaultConfig {
        minSdk = 24
        buildConfigField("String", "SDK_VERSION", "\"$sdkVersion\"")
        consumerProguardFiles("consumer-rules.pro")
    }

    buildFeatures {
        buildConfig = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    testOptions {
        unitTests.all {
            // Tests read gradle.properties to check the version reached the code.
            it.systemProperty("fishAgent.versionFile", rootProject.file("gradle.properties").path)
        }
    }
}

dependencies {
    testImplementation(libs.junit)
}
