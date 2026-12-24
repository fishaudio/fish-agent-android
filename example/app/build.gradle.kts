plugins {
    id("com.android.application")
}

// Where the app asks for a session token. 10.0.2.2 is the development machine
// as seen from the Android emulator; see the README for the token backend.
val tokenUrl = providers.gradleProperty("fishAgent.tokenUrl").orNull ?: "http://10.0.2.2:3001/agent-session"

// Lets `adb` drive the app for scripted checks (see the README). On in debug
// builds; pass -PfishAgent.automation=true to keep it in a release build.
val automationInRelease = providers.gradleProperty("fishAgent.automation").orNull == "true"

// Which echo canceller calls use: "auto" (the default) or "software". For
// trying the software one on a phone whose own lets the agent hear itself.
val echoCancellation = providers.gradleProperty("fishAgent.echoCancellation").orNull ?: "auto"

// Whether the app is told when its user talks into a muted microphone. With
// it on, a muted call sends silence where it otherwise mutes the microphone.
// This and the echo canceller above are what the app starts with; both can be
// changed on its settings screen.
val mutedSpeechDetection = providers.gradleProperty("fishAgent.mutedSpeechDetection").orNull == "true"

// For a test build that is handed to testers: an API key and an agent inside
// the APK, so that it makes calls with no token backend. Anyone who has such
// an APK can read the key, so it is a key made for testing, and the APK goes
// to people who may use that key. An app of your own never ships one.
// Pass them from the environment, not as text in a script:
//   ./gradlew :app:assembleRelease -PfishAgent.testApiKey="$KEY" -PfishAgent.testAgentId="$AGENT"
val testApiKey = providers.gradleProperty("fishAgent.testApiKey").orNull.orEmpty()
val testAgentId = providers.gradleProperty("fishAgent.testAgentId").orNull.orEmpty()

// Shown on the settings screen, to tell one test build from another: a commit, a run, a date.
val buildLabel = providers.gradleProperty("fishAgent.buildLabel").orNull.orEmpty()

/** A value as a Java string literal, for a BuildConfig field. */
fun quoted(value: String) = "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"") + "\""

android {
    namespace = "com.fishaudio.agent.example"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.fishaudio.agent.example"
        minSdk = 24
        targetSdk = 36
        versionCode = 1
        versionName = "1.0"
        buildConfigField("String", "TOKEN_URL", "\"$tokenUrl\"")
        buildConfigField("boolean", "AUTOMATION", "true")
        buildConfigField("String", "ECHO_CANCELLATION", "\"$echoCancellation\"")
        buildConfigField("boolean", "MUTED_SPEECH_DETECTION", "$mutedSpeechDetection")
        buildConfigField("String", "TEST_API_KEY", quoted(testApiKey))
        buildConfigField("String", "TEST_AGENT_ID", quoted(testAgentId))
        buildConfigField("String", "BUILD_LABEL", quoted(buildLabel))
    }

    buildFeatures {
        buildConfig = true
    }

    buildTypes {
        release {
            // Minified on purpose: the example doubles as the check that the
            // SDK survives R8 without extra rules.
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
            // An example, not a store build: signed with the debug key so it installs.
            signingConfig = signingConfigs.getByName("debug")
            buildConfigField("boolean", "AUTOMATION", automationInRelease.toString())
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    implementation("com.fishaudio.agent:agent-android-core:1.1.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
}
