import java.io.ByteArrayOutputStream
import java.util.Base64
import javax.inject.Inject

plugins {
    id("com.android.application")
}

// Release signing comes only from CI secrets (signing/README.md). Without them, no release APK
// is signed, so nothing can ever be installed over the everyday app with the wrong key.
val releaseKeystoreB64: String? = System.getenv("GUMPAPER_RELEASE_KEYSTORE_B64")?.takeIf { it.isNotBlank() }
val releasePassword: String? = System.getenv("GUMPAPER_RELEASE_PASSWORD")?.takeIf { it.isNotBlank() }
val releaseKeystoreFile = layout.buildDirectory.file("signing/release.keystore").get().asFile

// The version lives only in version.txt (tools/version/README.md).
val appVersion: String = providers.fileContents(rootProject.layout.projectDirectory.file("version.txt")).asText.get().trim()
check(Regex("""\d+\.\d+\.\d+""").matches(appVersion)) { "version.txt must hold a version like 0.2.0, not \"$appVersion\"" }

android {
    namespace = "app.gumpaper"
    compileSdk = 36

    defaultConfig {
        // Never change: a new application id is a new app with empty data.
        applicationId = "app.gumpaper"
        minSdk = 29
        targetSdk = 36
        // Android's own number: the CI run number, so every published build is newer than the last and installs over it.
        versionCode = (System.getenv("GITHUB_RUN_NUMBER") ?: "1").toInt()
        versionName = appVersion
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

    testOptions { animationsDisabled = true }

    // Data saved by earlier builds (OlderDataTest), for starting the app on it.
    sourceSets.getByName("androidTest").assets.srcDir("../store/src/test/resources")
    // The full bag of made-up data and the reading of everything in it (WholeBagTest).
    sourceSets.getByName("androidTest").kotlin.srcDir("../store/src/sample/kotlin")
}

dependencies {
    implementation(project(":core"))
    implementation(project(":text"))
    implementation(project(":store"))
    implementation(project(":ink"))
    // Hands Android the list in src/main/baseline-prof.txt, so the app is compiled ahead of time
    // once the tablet rests after an update, instead of warming up as each part is used.
    implementation(libs.profileinstaller)
    implementation(libs.serialization.json)

    testImplementation(libs.junit)
    androidTestImplementation(libs.androidx.test.ext)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.core)
}

/**
 * Takes the help guide's pictures again after a screen has changed: with one emulator running
 * (the tablet CI uses, a Pixel Tablet with API 34), `./gradlew :app:refreshGuidePictures`.
 * It empties the debug app first, so it refuses to run on a real tablet.
 */
abstract class RefreshGuidePictures @Inject constructor(private val exec: ExecOperations) : DefaultTask() {
    @get:Internal abstract val adb: RegularFileProperty
    @get:Internal abstract val assets: DirectoryProperty

    private fun adb(vararg args: String): String {
        val out = ByteArrayOutputStream()
        exec.exec { commandLine(listOf(adb.get().asFile.path) + args); standardOutput = out; errorOutput = out }
        return out.toString().trim()
    }

    @TaskAction fun refresh() {
        check(adb("shell", "getprop", "ro.kernel.qemu") == "1" || adb("shell", "getprop", "ro.boot.qemu") == "1") { "this empties the debug app, so it only runs on an emulator" }
        val taken = temporaryDir.resolve("taken").apply { deleteRecursively(); mkdirs() }
        // The pictures are taken without Android's bottom bar, and Android would explain that over the first one.
        val hint = "immersive_mode_confirmations"
        val before = adb("shell", "settings", "get", "secure", hint)
        adb("shell", "settings", "put", "secure", hint, "confirmed")
        try { take(taken) } finally { if (before.isEmpty() || before == "null") adb("shell", "settings", "delete", "secure", hint) else adb("shell", "settings", "put", "secure", hint, before) }
        for (look in listOf("light", "dark")) check(taken.resolve("$look.json").isFile && !taken.resolve(look).listFiles().isNullOrEmpty()) { "no $look pictures came off the emulator" }
        val into = assets.get().asFile
        into.deleteRecursively()
        taken.copyRecursively(into)
        adb("shell", "pm", "clear", "app.gumpaper.debug")
        logger.lifecycle("The guide's pictures are in $into. Look at them in the guide before committing.")
    }

    private fun take(taken: File) {
        for (look in listOf("light", "dark")) {
            adb("shell", "pm", "clear", "app.gumpaper.debug")
            val said = adb("shell", "am", "instrument", "-w", "-e", "class", "app.gumpaper.app.GuidePicturesTest", "-e", "guideLook", look, "app.gumpaper.debug.test/androidx.test.runner.AndroidJUnitRunner")
            check("OK (1 test)" in said) { "the $look pictures were not taken:\n$said" }
            adb("pull", "/sdcard/Android/data/app.gumpaper.debug/files/guide/.", taken.path)
        }
    }
}

tasks.register<RefreshGuidePictures>("refreshGuidePictures") {
    group = "help guide"
    description = "Takes the help guide's pictures again on a running emulator."
    dependsOn("installDebug", "installDebugAndroidTest")
    adb.set(androidComponents.sdkComponents.adb)
    assets.set(layout.projectDirectory.dir("src/main/assets/guide"))
}
