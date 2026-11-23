import com.vanniktech.maven.publish.AndroidSingleVariantLibrary
import kotlinx.validation.KotlinApiBuildTask
import kotlinx.validation.KotlinApiCompareTask
import org.jetbrains.kotlin.gradle.plugin.getKotlinPluginVersion
import org.jetbrains.kotlin.gradle.tasks.KotlinCompile

plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.maven.publish)
    alias(libs.plugins.api.validator)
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
        // android.util.Log is a stub on the JVM; let it return defaults instead of throwing.
        unitTests.isReturnDefaultValues = true
        unitTests.all {
            // Tests read gradle.properties to check the version reached the code.
            it.systemProperty("fishAgent.versionFile", rootProject.file("gradle.properties").path)
            // The conformance fixtures shared with the other SDKs, copied by scripts/sync-fixtures.sh.
            it.systemProperty("fishAgent.fixtures", file("src/test/resources/fixtures").path)
            it.inputs.dir(file("src/test/resources/fixtures"))
        }
    }
}

kotlin {
    // Every public declaration must say so: nothing becomes API by accident.
    explicitApi()
}

dependencies {
    // Flows and ComponentActivity (the permission helper) are part of the public API.
    api(libs.coroutines.core)
    api(libs.androidx.activity)
    implementation(libs.coroutines.android)
    // Never in the public API: apps must not need these libraries to call the SDK,
    // and can move LiveKit to a newer 2.x themselves.
    implementation(libs.serialization.json)
    // -PlivekitVersion=… builds against another LiveKit release (the weekly CI job uses it).
    implementation(providers.gradleProperty("livekitVersion").map { "io.livekit:livekit-android:$it" }.orElse(libs.livekit.map { it.toString() }))

    testImplementation(libs.junit)
    testImplementation(libs.coroutines.test)
}

// The public API, written to api/core.api and compared on every `check`.
// After a deliberate API change, run `./gradlew :core:apiDump` and commit the file.
//
// The validator plugin does not see Kotlin compiled by AGP itself (it looks
// for the separate Kotlin Android plugin), so its tasks are wired by hand.
dependencies {
    // What the validator's worker reads Kotlin metadata with. The plugin adds it
    // only when it finds a Kotlin plugin; match the compiler AGP brings.
    "bcv-rt-jvm-cp"("org.jetbrains.kotlin:kotlin-metadata-jvm:${getKotlinPluginVersion()}")
}

val apiBuild = tasks.register<KotlinApiBuildTask>("apiBuild") {
    inputClassesDirs.from(tasks.named<KotlinCompile>("compileReleaseKotlin").flatMap { it.destinationDirectory })
    outputApiFile.set(layout.buildDirectory.file("api/core.api"))
    runtimeClasspath.from(configurations.named("bcv-rt-jvm-cp-resolver"))
}

tasks.register<Copy>("apiDump") {
    description = "Writes the current public API to api/core.api."
    group = "verification"
    from(apiBuild.flatMap { it.outputApiFile })
    into(layout.projectDirectory.dir("api"))
}

val apiCheck = tasks.register<KotlinApiCompareTask>("apiCheck") {
    description = "Fails when the public API differs from api/core.api."
    group = "verification"
    projectApiFile.set(layout.projectDirectory.file("api/core.api"))
    generatedApiFile.set(apiBuild.flatMap { it.outputApiFile })
}

tasks.named("check") { dependsOn(apiCheck) }

// Publishing to Maven Central. See RELEASING.md.
//
// `./gradlew :core:publishAndReleaseToMavenCentral` uploads the signed library
// to the Central Portal and releases it. It needs the portal's user token and
// a signing key (RELEASING.md lists the properties); without them, builds and
// tests still work.
//
// `./gradlew :core:publishAllPublicationsToStagingRepository` writes the same
// artifacts to build/staging-repo instead, to look at what would be uploaded.
mavenPublishing {
    publishToMavenCentral(automaticRelease = true)
    // Maven Central requires signatures. A build without a key (CI, a local
    // check) can still publish to the staging directory, unsigned.
    if (providers.gradleProperty("signingInMemoryKey").isPresent) {
        signAllPublications()
    }
    coordinates("com.fishaudio.agent", "agent-android-core", sdkVersion)
    configure(AndroidSingleVariantLibrary(variant = "release", sourcesJar = true, publishJavadocJar = true))
    pom {
        name.set("Fish Agent Android SDK")
        description.set("Voice calls with a Fish Audio agent in a native Android app.")
        url.set("https://github.com/fishaudio/fish-agent-android")
        licenses {
            license {
                name.set("MIT License")
                url.set("https://opensource.org/licenses/MIT")
            }
        }
        developers {
            developer {
                id.set("fishaudio")
                name.set("Fish Audio")
                url.set("https://fish.audio")
            }
        }
        scm {
            url.set("https://github.com/fishaudio/fish-agent-android")
            connection.set("scm:git:https://github.com/fishaudio/fish-agent-android.git")
            developerConnection.set("scm:git:ssh://git@github.com/fishaudio/fish-agent-android.git")
        }
    }
}

publishing {
    repositories {
        maven {
            name = "staging"
            url = uri(layout.buildDirectory.dir("staging-repo"))
        }
    }
}
