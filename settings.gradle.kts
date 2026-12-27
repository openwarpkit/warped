pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

plugins { id("org.gradle.toolchains.foojay-resolver-convention") version "1.0.0" }

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
        maven {
            url = uri("https://jitpack.io")
            content { includeGroup("com.github.T8RIN.QuickieExtended") }
        }
    }
}

rootProject.name = "Warped"

include(":app")

if (providers.gradleProperty("warpedDnsLab").orNull == "true") {
    include(":dnsprobe")
    project(":dnsprobe").projectDir = file("qa/dns")
}
