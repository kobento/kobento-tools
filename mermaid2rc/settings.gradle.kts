pluginManagement { repositories { gradlePluginPortal(); mavenCentral() } }
dependencyResolutionManagement {
    repositories {
        google()          // androidx.compose.remote:* is published here
        mavenCentral()
    }
}
rootProject.name = "mermaid2rc"
