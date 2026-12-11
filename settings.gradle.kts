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
rootProject.name = "gumpaper"

// Plain-Kotlin modules: all product rules live here and test on any JVM.
include(":core", ":text", ":store", ":dataset")

// Android modules need Google's Maven repository. `-Pgumpaper.jvmOnly` leaves them out, for
// machines that can only reach Maven Central.
if (providers.gradleProperty("gumpaper.jvmOnly").orNull == null) {
    include(":ink", ":app")
}
