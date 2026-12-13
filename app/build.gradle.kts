plugins {
    id("com.android.application")
}

android {
    namespace = "com.master.screenrecorder"
    compileSdk = 37

    defaultConfig {
        applicationId = "com.master.screenrecorder"
        minSdk = 21
        targetSdk = 37
        versionCode = 2
        versionName = "1.0.1"
        // English only for now; keeps unused framework translations out of the APK.
        androidResources.localeFilters += listOf("en")
    }

    buildTypes {
        getByName("release") {
            isMinifyEnabled = true
            isShrinkResources = true
            isDebuggable = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            // No signingConfig on purpose. The release APK is built unsigned and is signed
            // by CI with apksigner, using a keystore that exists only in CI secrets.
        }
        getByName("debug") {
            // Same applicationId as release so the static launcher shortcuts resolve.
            versionNameSuffix = "-debug"
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        buildConfig = true
    }

    lint {
        abortOnError = true
        checkReleaseBuilds = true
        warningsAsErrors = false
        lintConfig = file("lint.xml")
    }

    packaging {
        resources {
            excludes += listOf(
                "META-INF/*.version",
                "META-INF/*.kotlin_module",
                "kotlin/**",
                "DebugProbesKt.bin"
            )
        }
    }

    // Do not embed the (Google-encrypted) dependency metadata block in the APK.
    dependenciesInfo {
        includeInApk = false
        includeInBundle = false
    }
}

// No `dependencies {}` block: the app uses only the Android framework. AGP adds
// kotlin-stdlib automatically because the sources are Kotlin.
