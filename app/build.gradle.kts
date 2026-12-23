import com.android.build.api.variant.FilterConfiguration
import javax.inject.Inject
import org.gradle.api.DefaultTask
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import org.gradle.process.ExecOperations

plugins {
    id("com.android.application")
}

// en strings.xml is generated from S("…"). These 106 locales are the committed i18n set.
val i18nLocales = listOf(
    "af",
    "am",
    "as",
    "az",
    "b+ceb",
    "b+en+001",
    "b+es+419",
    "b+sr+Latn",
    "be",
    "bg",
    "bn",
    "bs",
    "ca",
    "cs",
    "cy",
    "da",
    "de",
    "el",
    "en-rAU",
    "en-rCA",
    "en-rGB",
    "en-rIN",
    "es",
    "es-rUS",
    "et",
    "eu",
    "fi",
    "fo",
    "fr",
    "fr-rCA",
    "fy",
    "ga",
    "gd",
    "gl",
    "gu",
    "ha",
    "hi",
    "hr",
    "hu",
    "hy",
    "ig",
    "in",
    "is",
    "it",
    "ja",
    "jv",
    "ka",
    "kk",
    "km",
    "kn",
    "ko",
    "ku",
    "ky",
    "lb",
    "lo",
    "lt",
    "lv",
    "mg",
    "mi",
    "mk",
    "ml",
    "mn",
    "mr",
    "ms",
    "mt",
    "my",
    "nb",
    "ne",
    "nl",
    "nn",
    "or",
    "pa",
    "pl",
    "pt",
    "pt-rPT",
    "qu",
    "ro",
    "rm",
    "ru",
    "rw",
    "si",
    "sk",
    "sl",
    "so",
    "sq",
    "sr",
    "su",
    "sv",
    "sw",
    "ta",
    "te",
    "tg",
    "th",
    "tk",
    "tl",
    "tr",
    "tt",
    "uk",
    "uz",
    "vi",
    "xh",
    "yo",
    "zh-rCN",
    "zh-rHK",
    "zh-rTW",
    "zu",
)

// versionCode policy (orchestration-example android-gradle kit): app/versionCode.txt is the
// base; store versionCode = base*10 + digit (0 Play AAB, 1 armeabi-v7a, 2 arm64-v8a,
// 3 x86_64, 4-9 reserved). ./build_app --play sets the base from Play and commits it.
// libusb and libuvc are built from source in this app for these ABIs. 32-bit x86 has no digit and is dropped.
val versionCodeText = try {
    file("versionCode.txt").readText()
} catch (_: Exception) {
    error("versionCode: app/versionCode.txt is missing or unreadable")
}
val versionBase = versionCodeText.trim().toIntOrNull()
    ?: error("versionCode: app/versionCode.txt is '${versionCodeText.trim()}', not an integer")
require(versionBase in 1..210_000_000) { "versionCode: app/versionCode.txt base $versionBase is out of range" }
val abiDigit = mapOf("armeabi-v7a" to 1, "arm64-v8a" to 2, "x86_64" to 3)
// AGP refuses ABI splits in a bundle build ("disable building multiple APKs when building an
// Android app bundle", issuetracker 402800800), so a bundle task limits the ABIs with
// ndk.abiFilters instead and gets no splits.
val buildingBundle = gradle.startParameter.taskNames.any { it.substringAfterLast(':').startsWith("bundle") }

android {
    namespace = "com.davidlang.cameracast"
    compileSdk = 36
    defaultConfig {
        applicationId = "com.davidlang.cameracast"
        minSdk = 23
        targetSdk = 36
        versionCode = versionBase * 10          // digit 0: the Play AAB
        if (buildingBundle) {
            ndk { abiFilters += abiDigit.keys }
        }
        externalNativeBuild {
            cmake {
                arguments += listOf("-DANDROID_STL=c++_static")
            }
        }
        val described = providers.exec {
            workingDir = rootProject.projectDir
            isIgnoreExitValue = true
            // versionName: the build kit's rule (android-build-info version-name): git describe of the
            // newest commit that changed a build input, so docs/TODO/recipe-only commits keep the name;
            // the same on any branch, detached, after a merge and in F-Droid's clone.
            commandLine("python3", "android-build-info", "version-name")
        }
        val describeResult = described.result.get()
        if (describeResult.exitValue != 0) {
            val describeErr = described.standardError.asText.get().trim()
            error(
                "versionName: android-build-info version-name failed" +
                    if (describeErr.isEmpty()) "" else "\n$describeErr",
            )
        }
        val rawVersion = described.standardOutput.asText.get().trim()
        if (rawVersion.isEmpty()) {
            error("versionName: android-build-info version-name printed nothing")
        }
        versionName = rawVersion
    }
    val androidUserHome = System.getenv("ANDROID_USER_HOME")
        ?: error("ANDROID_USER_HOME unset; run ./build_app (sets worktree .android-shared)")
    signingConfigs {
        getByName("debug") {
            storeFile = file("$androidUserHome/debug.keystore")
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
    }
    buildTypes {
        getByName("debug") {
            signingConfig = signingConfigs.getByName("debug")
            isMinifyEnabled = false
            isShrinkResources = false
            isDebuggable = true
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            ndk {
                debugSymbolLevel = "SYMBOL_TABLE"
            }
        }
    }
    // Store flavors (DESIGN F32, F33). play: the Google Play AAB, with optional Play Billing tips
    // and INTERNET (src/play) for the tip and for local Chromecast setup. sideload: F-Droid, GitHub
    // and sideload APKs, with PayPal and Zelle tips, no billing library, and INTERNET for that local
    // Chromecast setup. Same applicationId and versionCode policy for both. The play flavor is for
    // the release bundle only (debug disabled below), so the standard debug build stays one APK per ABI.
    flavorDimensions += "store"
    productFlavors {
        create("sideload") { dimension = "store" }
        create("play") { dimension = "store" }
    }
    // One APK per ABI (no universal APK); the AAB keeps base*10.
    splits {
        abi {
            isEnable = !buildingBundle
            reset()
            include(*abiDigit.keys.toTypedArray())
            isUniversalApk = false
        }
    }
    androidResources {
        localeFilters += listOf("en") + i18nLocales
        generateLocaleConfig = true
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    sourceSets {
        getByName("main") {
            assets.srcDir(rootProject.file("docs/user-manual"))
            // Pinned Kite sender sources. Materialize with ./third_party/fetch-deps kite.
            val kiteAirplay = rootProject.file("third_party/kite/src/airplay/src/main/java")
            val kiteCapture = rootProject.file("third_party/kite/src/capture/src/main/java")
            if (!kiteAirplay.isDirectory || !kiteCapture.isDirectory) {
                error("Kite pin sources missing; run ./third_party/fetch-deps kite")
            }
            kotlin.srcDir(kiteAirplay)
            kotlin.srcDir(kiteCapture)
        }
    }
    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
        }
    }
}

kotlin {
    jvmToolchain(17)
}

// Catalog -> build-output strings and the S() resource map. Does not translate.
// AGP 9 takes generated directories from the variant, not sourceSets.srcDir(Provider).
abstract class GenerateI18nStrings : DefaultTask() {
    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val watched: ConfigurableFileCollection

    @get:Input
    abstract val locales: Property<String>

    @get:OutputDirectory
    abstract val resDir: DirectoryProperty

    @get:OutputDirectory
    abstract val kotlinDir: DirectoryProperty

    @get:Inject
    abstract val execOperations: ExecOperations

    @TaskAction
    fun generate() {
        val ktFile = kotlinDir.get().asFile.resolve(
            "com/davidlang/cameracast/I18nSentences.kt",
        )
        execOperations.exec {
            workingDir(project.rootProject.projectDir)
            commandLine("python3", "scripts/i18n_generate_resources.py")
            environment("PYTHONDONTWRITEBYTECODE", "1")
            environment("I18N_RES_DIR", resDir.get().asFile.absolutePath)
            environment("I18N_KT_FILE", ktFile.absolutePath)
            environment("I18N_LOCALES", locales.get())
        }
    }
}

val generateI18nStrings = tasks.register<GenerateI18nStrings>("generateI18nStrings") {
    watched.from(layout.projectDirectory.dir("src/main/i18n"))
    watched.from(layout.projectDirectory.dir("src/main/kotlin"))
    watched.from(rootProject.layout.projectDirectory.file("scripts/i18n_generate_resources.py"))
    watched.from(rootProject.layout.projectDirectory.file("scripts/i18n_catalog.py"))
    watched.from(rootProject.layout.projectDirectory.file("scripts/i18n-outstanding"))
    locales.set(i18nLocales.joinToString(","))
    resDir.set(layout.buildDirectory.dir("generated/i18n/res"))
    kotlinDir.set(layout.buildDirectory.dir("generated/i18n/kotlin"))
}

androidComponents {
    beforeVariants(selector().withFlavor("store" to "play").withBuildType("debug")) { it.enable = false }
    onVariants { variant ->
        variant.outputs.forEach { output ->
            val abi = output.filters.find { it.filterType == FilterConfiguration.FilterType.ABI }?.identifier
            if (abi != null) output.versionCode.set(versionBase * 10 + abiDigit.getValue(abi))
        }
        variant.sources.res?.addGeneratedSourceDirectory(
            generateI18nStrings,
            GenerateI18nStrings::resDir,
        )
        variant.sources.kotlin?.addGeneratedSourceDirectory(
            generateI18nStrings,
            GenerateI18nStrings::kotlinDir,
        )
    }
}

dependencies {
    val camerax = "1.6.2"
    implementation("androidx.camera:camera-core:$camerax")
    implementation("androidx.camera:camera-camera2:$camerax")
    implementation("androidx.camera:camera-lifecycle:$camerax")
    implementation("androidx.camera:camera-video:$camerax")
    implementation("androidx.camera:camera-view:$camerax")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("com.google.android.material:material:1.12.0")
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.activity:activity-ktx:1.9.3")
    implementation("androidx.lifecycle:lifecycle-service:2.8.7")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.11.0")
    implementation("org.bouncycastle:bcprov-jdk18on:1.82")
    implementation("org.jmdns:jmdns:3.6.1")
    add("playImplementation", "com.android.billingclient:billing-ktx:8.0.0")
    testImplementation("junit:junit:4.13.2")
}
