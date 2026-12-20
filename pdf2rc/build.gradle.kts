plugins {
    kotlin("jvm") version "2.4.21"
    application
}

dependencies {
    // The RemoteCompose document writer (plain JVM jars).
    implementation("androidx.compose.remote:remote-core:1.0.0-alpha25")
    implementation("androidx.compose.remote:remote-creation-core:1.0.0-alpha25")
    // PDFBox 2.0: the line PdfBox-Android follows, so the converter's source serves both.
    implementation("org.apache.pdfbox:pdfbox:2.0.32")
}

application { mainClass = "dev.kobento.pdf2rc.MainKt" }
