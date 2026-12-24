plugins {
    alias(libs.plugins.kotlin.jvm)
}

// Bytecode for Java 17 (Android's level), built by whatever JDK runs Gradle.
java { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
kotlin { compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }

// The full bag of made-up data (SampleData) and the reading of everything in it (WholeBag), also used by the app's emulator tests.
kotlin.sourceSets["test"].kotlin.srcDir("src/sample/kotlin")

dependencies {
    api(project(":core"))
    api(project(":text"))
    implementation(libs.serialization.json)
    testImplementation(libs.sqlite.jdbc)
    testImplementation(kotlin("test"))
    testImplementation(libs.junit)
}

tasks.test {
    testLogging { events("failed"); exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL }
}

// The heavy dataset benchmark (PERF-11, ENG-11): `./gradlew :store:bench`. Kept out of `test`
// because it writes a full-size Bible with 3,000 notes first.
tasks.test { exclude("**/bench/**") }
val bench by tasks.registering(Test::class) {
    description = "Times the study data paths on the PERF-11 Bible data."
    group = "verification"
    testClassesDirs = sourceSets["test"].output.classesDirs
    classpath = sourceSets["test"].runtimeClasspath
    filter { includeTestsMatching("app.gumpaper.store.bench.*") }
    systemProperty("gumpaper.bench", "true")
    systemProperty("gumpaper.benchOut", layout.buildDirectory.dir("bench").get().asFile.path)
    maxHeapSize = "2g"
    outputs.upToDateWhen { false }
    testLogging { events("failed", "standard_out"); exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL; showStandardStreams = true }
}

// Keeps a sample of what this build saves, for later builds to open (OlderDataTest, ADR 0009):
// `./gradlew :store:saveSampleData`, from 1.0 on whenever the schema or a stored format has changed (see the README).
val saveSampleData by tasks.registering(Test::class) {
    description = "Adds this build's sample data to src/test/resources/older."
    group = "build"
    testClassesDirs = sourceSets["test"].output.classesDirs
    classpath = sourceSets["test"].runtimeClasspath
    filter { includeTestsMatching("app.gumpaper.store.SaveSampleData") }
    systemProperty("gumpaper.olderData", layout.projectDirectory.dir("src/test/resources/older").asFile.path)
    outputs.upToDateWhen { false }
    testLogging { events("failed", "standard_out"); showStandardStreams = true }
}
