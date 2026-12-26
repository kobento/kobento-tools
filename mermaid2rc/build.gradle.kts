plugins {
    kotlin("jvm") version "2.4.21"
    `java-library`
    application
}

// (As a sibling checkout, taken in by another build: includeBuild("../kobento-tools/mermaid2rc"), then "dev.kobento:mermaid2rc".)
group = "dev.kobento"
version = "0.1"

dependencies {
    // The RemoteCompose document writer (plain JVM jars): only the renderer and the command use it.
    api("androidx.compose.remote:remote-core:1.0.0-alpha25")
    api("androidx.compose.remote:remote-creation-core:1.0.0-alpha25")
    testImplementation(kotlin("test"))
}

tasks.test { useJUnitPlatform() }

application { mainClass = "dev.kobento.mermaid.MainKt" }
