plugins {
    alias(libs.plugins.android.application)
}

android {
    namespace = "com.systemmonitor.root"
    buildToolsVersion = "37.0.0"
    compileSdk {
        version = release(37) { minorApiLevel = 1 }
    }

    defaultConfig {
        applicationId = "com.systemmonitor.root"
        minSdk = 29
        targetSdk = 35
        versionCode = 5
        versionName = "3.0"
    }

    // Fixed debug key kept next to the project (../../keys/) so every local
    // build installs as an update over the previous one (the default
    // ~/.android key is regenerated between sessions and breaks updates).
    // When the keystore is absent (e.g. CI or a fresh clone), builds fall
    // back to the standard debug signing key so the project still builds
    // anywhere; provide your own keystore for distribution builds.
    val fixedKeystore = file("../../keys/housa-debug.keystore")
    val hasFixedKey = fixedKeystore.exists()
    signingConfigs {
        if (hasFixedKey) {
            create("housaDebug") {
                storeFile = fixedKeystore
                storePassword = "android"
                keyAlias = "androiddebugkey"
                keyPassword = "android"
            }
        }
    }

    buildTypes {
        debug {
            if (hasFixedKey) {
                signingConfig = signingConfigs.getByName("housaDebug")
            }
        }
        release {
            // Lean build: R8 minification + resource shrinking ON.
            // The app uses no reflection on its own classes (no WorkManager,
            // no serialization), so shrinking is safe; proguard-rules.pro
            // additionally keeps our class names as a belt-and-braces measure.
            optimization {
                enable = true
            }
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            if (hasFixedKey) {
                signingConfig = signingConfigs.getByName("housaDebug")
            }
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
    testOptions {
        // Let JVM unit tests touch the pure static parsers even when the
        // enclosing class has Android static initializers (e.g. Cleaner).
        unitTests {
            isReturnDefaultValues = true
        }
    }
    buildFeatures {
        buildConfig = false
        // AIDL for the Shizuku UserService interface (IShellService).
        aidl = true
    }
    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }
}

dependencies {
    implementation(libs.shizuku.api)
    implementation(libs.shizuku.provider)
    testImplementation(libs.junit)
}
