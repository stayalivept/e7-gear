pluginManagement {
    repositories {
        google()
        mavenCentral { url = uri("https://repo1.maven.org/maven2") }
        gradlePluginPortal()
    }
}

include(":core", ":kit", ":app")
