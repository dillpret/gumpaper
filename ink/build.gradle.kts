plugins {
    id("com.android.library")
}

android {
    namespace = "app.gumpaper.ink"
    compileSdk = 36
    defaultConfig {
        minSdk = 29
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    // Android's own code scan. A new problem fails the build; the ones that were there when it was
    // added are in the baseline, which may only shrink (tools/quality/README.md).
    lint {
        baseline = file("lint-baseline.xml")
        warningsAsErrors = true
        textReport = true
        // These start failing by themselves when something new comes out. Versions are raised on purpose here.
        disable += setOf("GradleDependency", "NewerVersionAvailable", "AndroidGradlePluginVersion", "OldTargetApi")
        // Not for this app: it speaks one language, draws its screens without the layout editor, and
        // waits for some choices to reach storage on purpose.
        disable += setOf("SetTextI18n", "ViewConstructor", "ApplySharedPref")
    }

    buildTypes { create("preview") { initWith(getByName("release")) } }
}

dependencies {
    api(project(":core"))
    api(project(":text"))
    api(libs.ink.authoring)
    api(libs.ink.brush)
    api(libs.ink.geometry)
    api(libs.ink.rendering)
    api(libs.ink.strokes)
    api(libs.motionprediction)
}

kotlin {
    compilerOptions { optIn.add("androidx.ink.brush.ExperimentalInkCustomBrushApi") }
}

dependencies {
    androidTestImplementation(libs.androidx.test.ext)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.junit)
}
