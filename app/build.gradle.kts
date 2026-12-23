import java.util.Base64

plugins {
    id("com.android.application")
}

// Release signing comes only from CI secrets (signing/README.md). Without them, no release APK
// is signed, so nothing can ever be installed over the everyday app with the wrong key.
val releaseKeystoreB64: String? = System.getenv("GUMPAPER_RELEASE_KEYSTORE_B64")?.takeIf { it.isNotBlank() }
val releasePassword: String? = System.getenv("GUMPAPER_RELEASE_PASSWORD")?.takeIf { it.isNotBlank() }
val releaseKeystoreFile = layout.buildDirectory.file("signing/release.keystore").get().asFile

android {
    namespace = "app.gumpaper"
    compileSdk = 36

    defaultConfig {
        // Never change: a new application id is a new app with empty data.
        applicationId = "app.gumpaper"
        minSdk = 29
        targetSdk = 36
        // CI run number, so every published build is newer than the last and installs over it.
        versionCode = (System.getenv("GITHUB_RUN_NUMBER") ?: "1").toInt()
        versionName = "0.1." + (System.getenv("GITHUB_RUN_NUMBER") ?: "0")
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        testInstrumentationRunnerArguments["listener"] = "app.gumpaper.app.StuckTestWatch"
        buildConfigField("String", "COMMIT", "\"" + (System.getenv("GITHUB_SHA")?.take(7) ?: "dev") + "\"")
        resValue("string", "app_name", "GumPaper")
    }

    buildFeatures { buildConfig = true; resValues = true }

    signingConfigs {
        create("preview") {
            storeFile = rootProject.file("signing/preview.keystore")
            storePassword = "gumpaper-preview"
            keyAlias = "preview"
            keyPassword = "gumpaper-preview"
        }
        if (releaseKeystoreB64 != null && releasePassword != null) {
            create("release") {
                releaseKeystoreFile.parentFile.mkdirs()
                releaseKeystoreFile.writeBytes(Base64.getMimeDecoder().decode(releaseKeystoreB64))
                storeFile = releaseKeystoreFile
                storePassword = releasePassword
                keyAlias = "gumpaper"
                keyPassword = releasePassword
            }
        }
    }

    buildTypes {
        // The everyday app. Published only from main.
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.findByName("release")
        }
        // Pull-request and branch builds: a separate app with its own data, so trying one can
        // never touch the everyday app's notes. Same optimisation as release for honest feel.
        create("preview") {
            initWith(getByName("release"))
            applicationIdSuffix = ".preview"
            versionNameSuffix = "-preview"
            signingConfig = signingConfigs.getByName("preview")
            resValue("string", "app_name", "GumPaper Preview")
        }
        debug {
            applicationIdSuffix = ".debug"
            resValue("string", "app_name", "GumPaper Debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    testOptions { animationsDisabled = true }

    // Data saved by earlier builds (OlderDataTest), for starting the app on it.
    sourceSets.getByName("androidTest").assets.srcDir("../store/src/test/resources")
}

dependencies {
    implementation(project(":core"))
    implementation(project(":text"))
    implementation(project(":store"))
    implementation(project(":ink"))
    // Hands Android the list in src/main/baseline-prof.txt, so the app is compiled ahead of time
    // once the tablet rests after an update, instead of warming up as each part is used.
    implementation(libs.profileinstaller)

    testImplementation(libs.junit)
    androidTestImplementation(libs.androidx.test.ext)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.core)
}
