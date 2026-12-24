pluginManagement {
    repositories {
        google {
            content {
                includeGroupByRegex("com\\.android.*")
                includeGroupByRegex("com\\.google.*")
                includeGroupByRegex("androidx.*")
            }
        }
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositories {
        google()
        mavenCentral()
    }
}

rootProject.name = "medley"

include(":engine")     // Pure Kotlin: analysis maths, request parsing, layout, planning. No UI, no platform.
include(":shared")     // Compose Multiplatform UI, still renderer, platform adapters (Android today, iOS later).
include(":androidApp") // Thin Android shell: activity, manifest, R8 rules, baseline profile.
