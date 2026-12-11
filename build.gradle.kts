// The Android Gradle plugin and the Kotlin plugin must share the root classloader, or AGP's
// built-in Kotlin support fails. AGP comes only from Google's Maven repository, so it is put on
// the root classpath unless `-Pgumpaper.jvmOnly` is set (machines that only reach Maven Central).
buildscript {
    if (providers.gradleProperty("gumpaper.jvmOnly").orNull == null) {
        repositories { google(); mavenCentral() }
        dependencies { classpath("com.android.tools.build:gradle:${libs.versions.agp.get()}") }
    }
}

plugins {
    alias(libs.plugins.kotlin.jvm) apply false
}
