pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
        // LiveKit depends on com.github.davidliu:audioswitch, which is only published here.
        // Apps that use this SDK need this repository too. The filter is this build's own:
        // it keeps Gradle from asking JitPack for anything else, and an app builds without it.
        maven("https://jitpack.io") {
            content { includeGroupByRegex("com\\.github\\..*") }
        }
    }
}

rootProject.name = "fish-agent-android"
include(":core")
