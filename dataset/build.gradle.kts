plugins {
    alias(libs.plugins.kotlin.jvm)
}

// Bytecode for Java 17 (Android's level), built by whatever JDK runs Gradle.
java { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
kotlin { compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }

dependencies {
    implementation(project(":core"))
    implementation(project(":text"))
    testImplementation(kotlin("test"))
    testImplementation(libs.junit)
}

tasks.test {
    testLogging { events("failed"); exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL }
}

// Rebuilds the bundled OpenBible cross-reference snapshot (XrefSnapshotTool, ADR 0027).
tasks.register<JavaExec>("xrefSnapshot") {
    classpath = sourceSets["main"].runtimeClasspath
    mainClass.set("app.gumpaper.dataset.XrefSnapshotTool")
    args(providers.gradleProperty("zip").orNull ?: "missing -Pzip", rootProject.file("app/src/main/assets/xref/openbible.gpxr").path)
}
