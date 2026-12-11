plugins {
    id("com.android.application") version "9.4.1"
    // AGP 9 compiles Kotlin itself (built-in Kotlin 2.2.10); the Compose compiler plugin must match it.
    id("org.jetbrains.kotlin.plugin.compose") version "2.2.10"
}

android {
    namespace = "in.bipul.passman"
    compileSdk = 37

    defaultConfig {
        // Never change: a different applicationId is a different app, so installs can't upgrade in place.
        applicationId = "in.bipul.passman"
        minSdk = 26
        targetSdk = 37
        // CI passes -PversionCode / -PversionName from the release tag (1.2.3 -> 10203); local
        // builds use these defaults.
        versionCode = providers.gradleProperty("versionCode").map(String::toInt).getOrElse(1)
        versionName = providers.gradleProperty("versionName").getOrElse("1.0.0-dev")
    }

    signingConfigs {
        // CI decodes the stable keystore from the DEBUG_KEYSTORE_BASE64 secret and points
        // PASSMAN_KEYSTORE at it, so every release is signed with the same key (in-place upgrades).
        // Without it, release builds fall back to the local debug key so they still install.
        create("release") {
            val keystore = providers.environmentVariable("PASSMAN_KEYSTORE").orNull
            if (keystore != null) {
                storeFile = file(keystore)
                storePassword = providers.environmentVariable("PASSMAN_KEYSTORE_PASSWORD").getOrElse("android")
                keyAlias = providers.environmentVariable("PASSMAN_KEY_ALIAS").getOrElse("androiddebugkey")
                keyPassword = providers.environmentVariable("PASSMAN_KEY_PASSWORD").getOrElse("android")
            } else {
                initWith(getByName("debug"))
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.getByName("release")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    packaging {
        resources {
            // Kotlin reflection metadata; nothing in the app uses reflection.
            excludes += listOf("kotlin/**", "META-INF/*.kotlin_module", "META-INF/*.version", "DebugProbesKt.bin", "kotlin-tooling-metadata.json")
        }
    }

    dependenciesInfo {
        includeInApk = false
        includeInBundle = false
    }

    buildFeatures {
        compose = true
        // BuildConfig.VERSION_NAME is shown at the bottom of Settings.
        buildConfig = true
    }

    testOptions {
        unitTests.isIncludeAndroidResources = true
        // Robolectric's Android 16 sandbox reaches into JDK internals (FileDescriptor access).
        unitTests.all { it.jvmArgs("--add-exports=java.base/jdk.internal.access=ALL-UNNAMED") }
    }
}

dependencies {
    // 2026.09.00 (Compose 1.12, Material 3 1.4): the newest BOM that builds with compileSdk 37 as
    // released; Compose 1.13 needs the 37.1 platform.
    val composeBom = platform("androidx.compose:compose-bom:2026.09.00")
    implementation(composeBom)
    // Compose + Material 3, the activity glue for it (setContent, back handling, file pickers,
    // permission requests) and core KTX. No network, database or JSON libraries: the vault is one
    // encrypted file, and its crypto (Argon2id, AES-GCM), CSV and JSON code are the app's own.
    implementation("androidx.activity:activity-compose:1.13.0")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.core:core-ktx:1.19.1")
    // Fingerprint and face unlock: Android's biometric prompt, tied to a key in the Android Keystore.
    implementation("androidx.biometric:biometric:1.4.0")
    // Android 14+ passkeys & Credential Manager provider (offline; no Play Services auth dependency).
    implementation("androidx.credentials:credentials:1.6.0")
    // On-device credential transfer (FIDO Credential Exchange) with Google Password Manager and other
    // password managers. Google Play services carries it app to app on the phone; still no network
    // permission (PermissionsTest checks). The play-services artifact is the implementation the main
    // library finds through its manifest entry at runtime; without it every transfer fails.
    implementation("androidx.credentials.providerevents:providerevents:1.0.0-beta01")
    implementation("androidx.credentials.providerevents:providerevents-play-services:1.0.0-beta01")
    // Scanning 2FA QR codes: CameraX for the camera, ZXing (offline, pure Java) to read the code.
    implementation("androidx.camera:camera-camera2:1.6.2")
    implementation("androidx.camera:camera-lifecycle:1.6.2")
    implementation("androidx.camera:camera-view:1.6.2")
    implementation("com.google.zxing:core:3.5.4")

    testImplementation(composeBom)
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.18.1")
    testImplementation("androidx.compose.ui:ui-test-junit4")
    // Compose's test library brings Espresso 3.5, which can't drive input on Android 15+ under Robolectric.
    testImplementation("androidx.test.espresso:espresso-core:3.7.0")
    testImplementation("androidx.test:core:1.7.0")
    // A second, independent Argon2id implementation to check the app's own against (tests only).
    testImplementation("org.bouncycastle:bcprov-jdk18on:1.87")
    // Registers the empty activity Compose UI tests run in (debug builds only).
    debugImplementation(composeBom)
    debugImplementation("androidx.compose.ui:ui-test-manifest")
}
