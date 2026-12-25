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
    }
}
rootProject.name = "Jarvis"
include(":app")

// Only for the virtual phone test; see ci/stub.
if (System.getenv("JARVIS_STUBS") != null) {
    include(":stub")
    project(":stub").projectDir = file("ci/stub")
}
