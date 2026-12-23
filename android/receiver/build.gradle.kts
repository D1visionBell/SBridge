plugins {
    id("com.android.application")
}

android {
    namespace = "app.sbridge.receiver"
    compileSdk = 36
    sourceSets["main"].kotlin.directories.add("../shared/src/main/java")
    sourceSets["main"].res.directories.add("../shared/src/main/res")

    // Required for the custom HANOFER_TEST BuildConfig field below
    // (AGP disables BuildConfig generation by default).
    buildFeatures { buildConfig = true }
    sourceSets["main"].assets.directories.add("../shared/src/main/assets")
    sourceSets["main"].jniLibs.directories.add("../shared/src/main/jniLibs")
    sourceSets["test"].resources.directories.add("../../tests")
    sourceSets["androidTest"].kotlin.directories.add("../shared/src/androidTest/java")

    bundle {
        language { enableSplit = false }
    }

    androidResources {
        localeFilters += listOf("en", "fa")
    }

    defaultConfig {
        applicationId = "app.sbridge.android.receiver"
        minSdk = 29
        targetSdk = 36
        versionCode = 67
        versionName = "0.1.66"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        buildConfigField("boolean", "HANOFER_TEST", (providers.gradleProperty("hanoferTest").orNull == "true").toString())
    }


    // SBridge fork signing: use the committed fork keystore (android/sbridge.jks) when present,
    // with passwords from Gradle properties / environment (never hard-coded here); otherwise fall
    // back to the debug key so CI artifacts are installable without any secrets. A committed
    // keystore gives a stable signer across CI runs, so in-place updates keep pairing data.
    // Generate once with: keytool -genkeypair -keystore sbridge.jks -alias sbridge -keyalg RSA -keysize 4096 -validity 10950
    signingConfigs {
        create("fork") {
            val forkKeystore = file("../sbridge.jks")
            if (forkKeystore.exists()) {
                storeFile = forkKeystore
                // Blank values count as unset: CI passes empty strings for
                // optional secrets that were not configured.
                storePassword = providers.gradleProperty("sbridgeKeystorePassword").orNull?.takeIf { it.isNotBlank() }
                    ?: System.getenv("SBRIDGE_KEYSTORE_PASSWORD")?.takeIf { it.isNotBlank() }
                keyAlias = providers.gradleProperty("sbridgeKeyAlias").orNull?.takeIf { it.isNotBlank() }
                    ?: System.getenv("SBRIDGE_KEY_ALIAS")?.takeIf { it.isNotBlank() } ?: "sbridge"
                keyPassword = providers.gradleProperty("sbridgeKeyPassword").orNull?.takeIf { it.isNotBlank() }
                    ?: System.getenv("SBRIDGE_KEY_PASSWORD")?.takeIf { it.isNotBlank() } ?: storePassword
            }
        }
    }
    buildTypes {
        release {
            signingConfig = if (file("../sbridge.jks").exists()) signingConfigs.getByName("fork")
                else signingConfigs.getByName("debug")
            when (providers.gradleProperty("receiverAbi").getOrElse("arm")) {
                "arm" -> ndk.abiFilters.addAll(listOf("armeabi-v7a", "arm64-v8a"))
                "arm64" -> ndk.abiFilters.add("arm64-v8a")
                "universal" -> Unit
                else -> error("receiverAbi must be arm, arm64 or universal")
            }
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    implementation("androidx.autofill:autofill:1.3.0")
    implementation("androidx.camera:camera-camera2:1.5.3")
    implementation("androidx.camera:camera-lifecycle:1.5.3")
    implementation("androidx.camera:camera-view:1.5.3")
    implementation("com.google.android.material:material:1.13.0")
    implementation("com.google.zxing:core:3.5.3")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20250517")
    androidTestImplementation("androidx.test:core:1.7.0")
    androidTestImplementation("androidx.test:runner:1.7.0")
    androidTestImplementation("androidx.test.uiautomator:uiautomator:2.3.0")
    androidTestImplementation("junit:junit:4.13.2")
}
