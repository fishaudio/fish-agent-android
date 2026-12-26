import java.util.Properties
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.tasks.KotlinCompile

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// The version the SDK's own build is at, which is what the staging folder holds.
val sdkVersion: String = Properties()
    .apply { rootDir.resolve("../../gradle.properties").inputStream().use(::load) }
    .getProperty("VERSION_NAME")

android {
    namespace = "com.fishaudio.agent.compat"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.fishaudio.agent.compat"
        minSdk = 24
        targetSdk = 36
        versionCode = 1
        versionName = "1"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

dependencies {
    implementation("com.fishaudio.agent:agent-android-core:$sdkVersion")
}

// Compiling is the check, so it is never skipped. Kotlin's Gradle plugin
// compares what the classes on the classpath declare, not the Kotlin version
// they were written for: an SDK rebuilt for a newer Kotlin looks unchanged to
// it, and a build folder left from an earlier run would pass without compiling.
tasks.withType<KotlinCompile>().configureEach {
    outputs.upToDateWhen { false }
}
