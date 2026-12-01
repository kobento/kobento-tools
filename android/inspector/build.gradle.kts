// The live inspector's in-app agent: a debug-only library a host adds with
// debugImplementation(project(":inspector")) (or its artifact). It starts itself (a content
// provider) and serves the RemoteCompose players on screen over a local socket that
// `adb forward` reaches: kobento-mcp/mcp/live-server.mjs is the client. See README.md.
plugins {
    alias(libs.plugins.android.library)
}

android {
    namespace = "dev.kobento.rcinspector"
    compileSdk = 37
    defaultConfig { minSdk = 26 }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    // The player's API is @RestrictTo(LIBRARY_GROUP) in the alphas: reaching into it is the point.
    lint { disable += "RestrictedApi" }
}

dependencies {
    // The player the host uses (gradle.properties' remoteVersion), compile-only: the host brings it.
    val remote = providers.gradleProperty("remoteVersion").get()
    @Suppress("UseTomlInstead")
    compileOnly("androidx.compose.remote:remote-player-view:$remote")
    @Suppress("UseTomlInstead")
    compileOnly("androidx.compose.remote:remote-core:$remote")
    @Suppress("UseTomlInstead")
    compileOnly("androidx.compose.remote:remote-player-core:$remote")
    // AccessibilityNodeInfoCompat, ViewCompat: the player's accessibility delegate (the host has it).
    compileOnly(libs.core.ktx)
    @Suppress("UseTomlInstead")   // ExploreByTouchHelper, the player's accessibility delegate
    compileOnly("androidx.customview:customview:1.1.0")
}
