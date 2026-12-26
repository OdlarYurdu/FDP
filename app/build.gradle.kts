plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

// Release signing is optional: it is used only when the four FDP_* variables exist (see README).
val releaseKeystore: String? = System.getenv("FDP_KEYSTORE_FILE")

android {
    namespace = "az.odlaryurdu.fdp"
    compileSdk { version = release(37) { minorApiLevel = 2 } }

    defaultConfig {
        applicationId = "az.odlaryurdu.fdp"
        minSdk = 31
        targetSdk = 37
        versionCode = 18
        versionName = "2.2.0"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    // One small APK per CPU type plus a universal one.
    splits {
        abi {
            isEnable = true
            reset()
            include("arm64-v8a", "armeabi-v7a", "x86_64")
            isUniversalApk = true
        }
    }

    signingConfigs {
        if (releaseKeystore != null) {
            create("release") {
                storeFile = file(releaseKeystore)
                storePassword = System.getenv("FDP_KEYSTORE_PASSWORD")
                keyAlias = System.getenv("FDP_KEY_ALIAS")
                keyPassword = System.getenv("FDP_KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.findByName("release") ?: signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    packaging {
        resources.excludes += "/META-INF/{AL2.0,LGPL2.1}"
        // Libraries bring it for phones with old Intel processors. None of them has Android 12, and the scanner has no engine for them.
        jniLibs.excludes += "lib/x86/**"
        // As it is in the repository, so that .github/inspect.sh can compare it.
        jniLibs.keepDebugSymbols += "**/libscan.so"
    }

    testOptions.unitTests.all {
        // The tests read the models and fonts right from the sources, so they have to run again when these change.
        it.inputs.dir("src/main/assets").withPropertyName("assets").withPathSensitivity(PathSensitivity.RELATIVE)
        // The engine of the scanner, built for Linux.
        val engine = rootProject.file("scan/engine/linux")
        it.inputs.dir(engine).withPropertyName("engine").withPathSensitivity(PathSensitivity.RELATIVE)
        it.systemProperty("java.library.path", engine.path)
    }

    lint {
        warningsAsErrors = false
        abortOnError = true
    }
}

dependencies {
    implementation(platform(libs.compose.bom))
    implementation(libs.androidx.core)
    implementation(libs.androidx.splash)
    implementation(libs.androidx.activity)
    implementation(libs.androidx.lifecycle.viewmodel)
    implementation(libs.androidx.lifecycle.runtime)
    implementation(libs.compose.ui)
    implementation(libs.compose.foundation)
    implementation(libs.compose.material3)
    implementation(libs.compose.icons)
    implementation(libs.coroutines)
    implementation(libs.mupdf)
    implementation(libs.camera.core)
    implementation(libs.camera.camera2)
    implementation(libs.camera.lifecycle)
    implementation(libs.camera.view)

    testImplementation(libs.junit)
    testImplementation(libs.json)

    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(libs.androidx.runner)
    androidTestImplementation(libs.uiautomator)
}
