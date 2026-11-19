plugins {
    id("com.android.application")
}

android {
    namespace = "com.davidlang.cameracast"
    compileSdk = 36
    defaultConfig {
        applicationId = "com.davidlang.cameracast"
        minSdk = 23
        targetSdk = 36
        val versionCodeText = try {
            file("versionCode.txt").readText()
        } catch (_: Exception) {
            error("versionCode: app/versionCode.txt is missing or unreadable")
        }
        versionCode = versionCodeText.trim().toIntOrNull()
            ?: error("versionCode: app/versionCode.txt is '${versionCodeText.trim()}', not an integer")
        val described = providers.exec {
            workingDir = rootProject.projectDir
            isIgnoreExitValue = true
            commandLine(
                "bash",
                "-c",
                "set -euo pipefail\n" +
                    "BRANCH_NAME=\$(git rev-parse --abbrev-ref HEAD)\n" +
                    "if git rev-parse --verify \"refs/tags/\${BRANCH_NAME}-start\" >/dev/null; then\n" +
                    "  git describe --tags --match \"\${BRANCH_NAME}-start\"\n" +
                    "else\n" +
                    "  git describe --always --exclude '*+*'\n" +
                    "fi\n",
            )
        }
        val describeResult = described.result.get()
        if (describeResult.exitValue != 0) {
            val describeErr = described.standardError.asText.get().trim()
            error(
                "versionName: git describe failed" +
                    if (describeErr.isEmpty()) "" else "\n$describeErr",
            )
        }
        val rawVersion = described.standardOutput.asText.get().trim()
        if (rawVersion.isEmpty()) {
            error("versionName: git describe printed nothing")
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
    androidResources {
        localeFilters += listOf("en")
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    sourceSets {
        getByName("main") {
            assets.srcDir(rootProject.file("docs/user-manual"))
        }
    }
}

kotlin {
    jvmToolchain(17)
}

dependencies {
    val camerax = "1.6.2"
    implementation("androidx.camera:camera-core:$camerax")
    implementation("androidx.camera:camera-camera2:$camerax")
    implementation("androidx.camera:camera-lifecycle:$camerax")
    implementation("androidx.camera:camera-video:$camerax")
    implementation("androidx.camera:camera-view:$camerax")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.activity:activity-ktx:1.9.3")
    implementation("androidx.lifecycle:lifecycle-service:2.8.7")
    testImplementation("junit:junit:4.13.2")
}
