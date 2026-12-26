// An app built with Kotlin 2.1.0, the oldest Kotlin the SDK promises to work
// with, against the SDK as it would be published. It is never installed: that
// it compiles is the check. CI builds it after it has written the SDK's Maven
// artifacts; see README.md in this folder.
//
// The versions here are old on purpose. Kotlin 2.1 does not run with the
// Android Gradle Plugin and the Gradle the SDK itself is built with, so this
// build has a Gradle wrapper of its own.
pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
    plugins {
        id("com.android.application") version "8.13.2"
        id("org.jetbrains.kotlin.android") version "2.1.0"
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        // The SDK comes from the folder `./gradlew :core:publishAllPublicationsToStagingRepository`
        // writes, and from nowhere else: without that folder the build fails,
        // it does not fall back to a release on Maven Central.
        exclusiveContent {
            forRepository { maven(url = rootDir.resolve("../../core/build/staging-repo")) }
            filter { includeGroup("com.fishaudio.agent") }
        }
        google()
        mavenCentral()
        maven("https://jitpack.io") {
            content { includeGroupByRegex("com\\.github\\..*") }
        }
    }
}

rootProject.name = "kotlin-2-1-app"
