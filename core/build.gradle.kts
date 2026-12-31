import com.vanniktech.maven.publish.AndroidSingleVariantLibrary
import kotlinx.validation.KotlinApiBuildTask
import kotlinx.validation.KotlinApiCompareTask
import org.jetbrains.kotlin.gradle.dsl.KotlinVersion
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

// An app can move LiveKit to a newer 2.x than the one the SDK is compiled
// against. -PlivekitRuntimeVersion=… gives the tests the LiveKit such an app
// would have: the SDK's classes stay compiled against the version in
// libs.versions.toml, as a release's are, and only what the tests run with
// changes. The weekly CI job uses it with the newest release.
val livekitCompiledAgainst: String = libs.versions.livekit.get()
val livekitForTests: String =
    providers.gradleProperty("livekitRuntimeVersion").orNull?.takeIf { it.isNotBlank() } ?: livekitCompiledAgainst
if (livekitForTests != livekitCompiledAgainst) {
    configurations
        .matching { it.name.endsWith("UnitTestRuntimeClasspath") || it.name.endsWith("AndroidTestRuntimeClasspath") }
        .configureEach {
            resolutionStrategy.eachDependency {
                if (requested.group == "io.livekit" && requested.name == "livekit-android") {
                    useVersion(livekitForTests)
                    because("-PlivekitRuntimeVersion")
                }
            }
        }
}

android {
    namespace = "com.fishaudio.agent"
    compileSdk = 36

    defaultConfig {
        minSdk = 24
        consumerProguardFiles("consumer-rules.pro")
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        // A test on the device checks that this is the LiveKit it runs with.
        testInstrumentationRunnerArguments["fishAgent.livekit"] = livekitForTests
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    testOptions {
        // android.util.Log is a stub on the JVM; let it return defaults instead of throwing.
        unitTests.isReturnDefaultValues = true
        unitTests.all {
            // A test checks that this is the LiveKit on its classpath.
            it.systemProperty("fishAgent.livekit", livekitForTests)
            // Tests read gradle.properties to check the version reached the code.
            it.systemProperty("fishAgent.versionFile", rootProject.file("gradle.properties").path)
            // The conformance fixtures shared with the other SDKs, copied by scripts/sync-fixtures.sh.
            it.systemProperty("fishAgent.fixtures", file("src/test/resources/fixtures").path)
            it.inputs.dir(file("src/test/resources/fixtures"))
            // The tests of the version the docs name, and of the links between the docs, read these.
            val pages = rootProject.files("README.md", "CONTRIBUTING.md", "RELEASING.md", "CHANGELOG.md", "example/README.md") +
                rootProject.fileTree("docs") { include("*.md") }
            it.inputs.files(pages, rootProject.files("gradle.properties", "example/app/build.gradle.kts"))
            // What a link points at has to be there, and a page it points into has to have the heading.
            val linked = provider { linkedFrom(pages.files) }
            it.inputs.property("fishAgent.linked", linked.map { targets -> targets.map { "${it.relativeTo(rootDir)}: ${kindOf(it)}" } })
            it.inputs.files(linked.map { targets -> targets.filter { it.isFile && it.extension == "md" } })
            // The tests of the API file and of the source layout read these.
            it.inputs.file(file("api/core.api"))
            it.inputs.dir(file("src/main/kotlin"))
            // The POM as it would be published, for the test of what an app's Kotlin compiler has to read.
            val pom = layout.buildDirectory.file("publications/maven/pom-default.xml")
            it.dependsOn("generatePomFileForMavenPublication")
            it.systemProperty("fishAgent.pom", pom.get().asFile.path)
            it.inputs.file(pom)
        }
    }
}

kotlin {
    // Every public declaration must say so: nothing becomes API by accident.
    explicitApi()

    // What an app's compiler has to read. A Kotlin compiler reads the classes of
    // its own language version and of the next one, so these two lines are what
    // lets an app built with Kotlin 2.1 use the SDK. Without them they would
    // follow the compiler the Android Gradle Plugin brings, and an upgrade of
    // the plugin would raise what apps need without a word.
    compilerOptions {
        languageVersion.set(KotlinVersion.KOTLIN_2_2)
        apiVersion.set(KotlinVersion.KOTLIN_2_2)
    }

    // The same for the standard library the POM names: an app's compiler reads that too.
    coreLibrariesVersion = "2.2.10"
}

// The version reaches the code as an internal Kotlin constant. AGP's BuildConfig
// would be a public Java class in the SDK's package, one that explicitApi does
// not see and the API file does not list.
abstract class GenerateSdkVersion : DefaultTask() {
    @get:Input
    abstract val version: Property<String>

    @get:OutputDirectory
    abstract val outputDir: DirectoryProperty

    @TaskAction
    fun generate() {
        val file = outputDir.get().file("com/fishaudio/agent/internal/SdkVersion.kt").asFile
        file.parentFile.mkdirs()
        file.writeText(
            "package com.fishaudio.agent.internal\n\n" +
                "internal const val SDK_VERSION: String = \"${version.get()}\"\n",
        )
    }
}

androidComponents {
    onVariants { variant ->
        val name = variant.name.replaceFirstChar { it.uppercase() }
        val generate = tasks.register<GenerateSdkVersion>("generate${name}SdkVersion") {
            version.set(sdkVersion)
        }
        variant.sources.kotlin?.addGeneratedSourceDirectory(generate, GenerateSdkVersion::outputDir)
    }
}

dependencies {
    // Flows and ComponentActivity (the permission helper) are part of the public API.
    api(libs.coroutines.core)
    api(libs.androidx.activity)
    implementation(libs.coroutines.android)
    // Never in the public API: apps must not need these libraries to call the SDK,
    // and can move LiveKit to a newer 2.x themselves.
    implementation(libs.serialization.json)
    implementation(libs.livekit)

    testImplementation(libs.junit)
    testImplementation(libs.coroutines.test)
    testImplementation(libs.asm)

    // Tests that need a device or an emulator, in src/androidTest.
    androidTestImplementation(libs.androidx.test.core)
    androidTestImplementation(libs.androidx.test.junit)
    androidTestImplementation(libs.androidx.test.rules)
    androidTestImplementation(libs.androidx.test.runner)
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

/**
 * The files and folders of the repository that [pages] link to. The test of
 * the links reads the pages and looks for these. Without them among the
 * inputs of the unit tests, a target that is renamed or deleted leaves every
 * input as it was, and the test passes from the build cache without running.
 *
 * It takes every `](target)` of a page, code blocks included, where the test
 * leaves those out: one input too many reruns the tests, one too few hides a
 * broken link.
 */
fun linkedFrom(pages: Set<File>): List<File> =
    pages.flatMap { page ->
        Regex("""]\(([^)\s#]+)""").findAll(page.readText()).map { it.groupValues[1] }
            .filterNot { Regex("^[a-z]+:").containsMatchIn(it) }
            .map { page.parentFile.resolve(it).normalize() }
    }.distinct().sorted()

/** Whether a link's target is there. Of a file that is no page only this matters, not what is in it. */
fun kindOf(target: File): String = when {
    target.isDirectory -> "folder"
    target.isFile -> "file"
    else -> "missing"
}
