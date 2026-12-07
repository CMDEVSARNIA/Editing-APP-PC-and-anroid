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
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
    }
}

rootProject.name = "EditForge"
include(":core")
include(":desktop")
// The Windows CI job builds only the desktop app: -Peditforge.desktopOnly=true skips Android (no SDK needed).
if (providers.gradleProperty("editforge.desktopOnly").orNull != "true") {
    include(":app")
}
