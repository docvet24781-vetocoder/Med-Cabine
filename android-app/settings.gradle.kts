pluginManagement {
    resolutionStrategy {
        eachPlugin {
            if (requested.id.id == "org.jetbrains.kotlin.plugin.compose") {
                // Resolve the Compose compiler plugin from its published Maven
                // implementation artifact. This avoids relying on the separate
                // Gradle Plugin Portal marker during CI repository outages.
                useModule("org.jetbrains.kotlin:compose-compiler-gradle-plugin:${requested.version}")
            }
        }
    }
    repositories {
        google()
        // Google-hosted Maven Central mirror provides an independent route for
        // Kotlin/Compose plugin artifacts when repo.maven.apache.org is flaky.
        maven { url = uri("https://maven-central.storage-download.googleapis.com/maven2/") }
        mavenCentral()
        gradlePluginPortal()
    }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        // Use the independent Google-hosted Maven Central mirror for runtime and
        // test dependencies too. Plugin-only mirroring left ordinary artifacts
        // exposed to Maven Central rate limiting on parallel API matrix jobs.
        maven { url = uri("https://maven-central.storage-download.googleapis.com/maven2/") }
        mavenCentral()
    }
}
rootProject.name = "MedCabine"
include(":app")
