plugins {
    alias(libs.plugins.kotlin.jvm)
}

// Bytecode for Java 17 (Android's level), built by whatever JDK runs Gradle.
java { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
kotlin { compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }

dependencies {
    api(project(":core"))
    api(project(":text"))
    testImplementation(libs.sqlite.jdbc)
    testImplementation(kotlin("test"))
    testImplementation(libs.junit)
}

tasks.test {
    testLogging { events("failed"); exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL }
}
