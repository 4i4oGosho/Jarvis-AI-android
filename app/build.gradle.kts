plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

val build = (System.getenv("JARVIS_BUILD") ?: "1").toInt()

android {
    namespace = "bg.gerdjika.jarvis"
    compileSdk = 35

    defaultConfig {
        applicationId = "bg.gerdjika.jarvis"
        minSdk = 30
        // 34 on purpose: the microphone service rules of 35+ forbid restarting after a reboot.
        targetSdk = 34
        versionCode = build
        versionName = "1.0.$build"
        buildConfigField("String", "REPO", "\"4i4oGosho/Jarvis-AI-android\"")
    }

    // "full" can read the screen and notifications; "lite" leaves those two services out,
    // for phones where Play Protect refuses to install an app that declares them.
    flavorDimensions += "reach"
    productFlavors {
        create("full") {
            dimension = "reach"
            buildConfigField("boolean", "FULL", "true")
        }
        create("lite") {
            dimension = "reach"
            buildConfigField("boolean", "FULL", "false")
            versionNameSuffix = "-lite"
        }
    }

    signingConfigs {
        create("release") {
            val f = file("release.p12")
            if (f.exists()) {
                storeFile = f
                storeType = "PKCS12"
                keyAlias = "jarvis"
                storePassword = System.getenv("KS_PASS") ?: "jarvis-local"
                keyPassword = System.getenv("KS_PASS") ?: "jarvis-local"
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.getByName("release")
            buildConfigField("boolean", "QA", "false")
            ndk { abiFilters += "arm64-v8a" }
        }
        debug {
            buildConfigField("boolean", "QA", "true")
            ndk { abiFilters += "x86_64" }
        }
        // Same optimised code as release, plus test hooks, for the emulator run in CI.
        create("qa") {
            initWith(getByName("release"))
            signingConfig = signingConfigs.getByName("debug")
            matchingFallbacks += "release"
            buildConfigField("boolean", "QA", "true")
            ndk {
                abiFilters.clear()
                abiFilters += listOf("x86_64", "arm64-v8a")          // the emulator, and a real Android on a processor like that of a phone
            }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    buildFeatures {
        compose = true
        buildConfig = true
    }
    packaging {
        jniLibs {
            useLegacyPackaging = true
            excludes += setOf("**/libsherpa-onnx-c-api.so", "**/libsherpa-onnx-cxx-api.so")
        }
        resources { excludes += setOf("/META-INF/{AL2.0,LGPL2.1}", "DebugProbesKt.bin") }
    }
    androidResources { noCompress += listOf("onnx") }
    testOptions { unitTests.isReturnDefaultValues = true }
    lint {
        checkReleaseBuilds = false
        abortOnError = false
    }
}

dependencies {
    implementation(files("libs/sherpa-onnx.aar"))
    implementation("com.microsoft.onnxruntime:onnxruntime-android:1.32.0")
    implementation("wang.harlon.quickjs:wrapper-android:3.2.3")             // the text part of the Bulgarian voice is JavaScript

    implementation(platform("androidx.compose:compose-bom:2024.12.01"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.animation:animation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("androidx.savedstate:savedstate-ktx:1.2.1")

    implementation("androidx.camera:camera-core:1.4.1")
    implementation("androidx.camera:camera-camera2:1.4.1")
    implementation("androidx.camera:camera-lifecycle:1.4.1")
    implementation("androidx.camera:camera-view:1.4.1")

    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("org.apache.commons:commons-compress:1.27.1")
    implementation("com.google.zxing:core:3.5.3")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
}
