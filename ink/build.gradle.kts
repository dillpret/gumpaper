plugins {
    alias(libs.plugins.android.library)
}

android {
    namespace = "app.gumpaper.ink"
    compileSdk = 36
    defaultConfig { minSdk = 29 }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildTypes { create("preview") { initWith(getByName("release")) } }
}

dependencies {
    api(project(":core"))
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
