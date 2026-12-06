plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.livingroom.home"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.livingroom.home"
        minSdk = 26
        // Android 9's rules: they still let an app join, leave and switch Wi-Fi, and use Bluetooth, by itself
        // (newer rules only allow that from the TV's own settings).
        targetSdk = 28
        // GitHub numbers each build, so every new build is an update of the one before.
        versionCode = (System.getenv("VERSION_CODE") ?: "1").toInt()
        versionName = "1." + (System.getenv("VERSION_CODE") ?: "0")
    }

    // Builds made on GitHub are signed with the Living Room key, so the apps can update themselves.
    signingConfigs {
        create("living") {
            storeFile = System.getenv("KEYSTORE")?.let { file(it) }
            storePassword = "livingroom"
            keyAlias = "remote"
            keyPassword = "livingroom"
            storeType = "pkcs12"
        }
    }

    buildTypes {
        debug {
            isMinifyEnabled = false
        }
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName(if (System.getenv("KEYSTORE") != null) "living" else "debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
    lint {
        abortOnError = false
        checkReleaseBuilds = false
    }
}

// Google's push messages: the line the phone uses to switch the TV on while it's off.
dependencies {
    implementation("com.google.firebase:firebase-messaging:24.0.3")
}

// One library: Google push messages (see the dependencies below). Otherwise only built-in Android APIs.
