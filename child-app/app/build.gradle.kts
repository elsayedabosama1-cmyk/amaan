import java.util.Properties
import java.io.FileInputStream

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

// Signing material comes from the environment (CI) or from keystore.properties (local machine).
// Neither file is committed: keystore.properties is in .gitignore and the keystore itself never
// enters the repository tree.
val localSigning = Properties().apply {
    val f = rootProject.file("keystore.properties")
    if (f.exists()) FileInputStream(f).use { load(it) }
}

fun signingValue(envName: String, propName: String): String? =
    (System.getenv(envName) ?: localSigning.getProperty(propName))?.takeIf { it.isNotBlank() }

val keyStorePath = signingValue("AMAAN_KEYSTORE_PATH", "storeFile")
val keyStorePassword = signingValue("AMAAN_STORE_PASSWORD", "storePassword")
val keyAliasValue = signingValue("AMAAN_KEY_ALIAS", "keyAlias")
val keyPasswordValue = signingValue("AMAAN_KEY_PASSWORD", "keyPassword")
val signingReady = keyStorePath != null && keyStorePassword != null &&
    keyAliasValue != null && keyPasswordValue != null && file(keyStorePath).exists()

// Every build must carry a versionCode that never repeats, otherwise Android refuses the update.
// CI passes the commit count; a local build falls back to the next code after 0.2.7 (vc 10).
val buildVersionCode = (System.getenv("AMAAN_VERSION_CODE") ?: "13").toIntOrNull() ?: 13

android {
    namespace = "com.amaan.app"
    compileSdk = 36
    defaultConfig {
        applicationId = "com.amaan.app"
        minSdk = 26
        targetSdk = 36
        versionCode = buildVersionCode
        versionName = "0.4.1"

        // The relay address is compiled in, not typed on the phone: a release build has no field to
        // edit, so nobody who picks up the phone can point this app at their own server and become
        // "the parent". CI or a local build may override it; the fallback is the relay this build
        // line has always used, and the real production address belongs in the build that ships.
        val relayUrl = (System.getenv("AMAAN_RELAY_URL")
            ?: (findProperty("amaanRelayUrl") as String?))
            ?.takeIf { it.isNotBlank() }
            ?: "https://amaan-backend.elsayedabosama1.workers.dev"
        buildConfigField("String", "RELAY_URL", "\"$relayUrl\"")
    }

    signingConfigs {
        if (signingReady) {
            create("amaan") {
                storeFile = file(keyStorePath!!)
                storePassword = keyStorePassword
                keyAlias = keyAliasValue
                keyPassword = keyPasswordValue
            }
        }
    }

    buildTypes {
        // The debug APK is what gets sideloaded onto the phones, so it must be signed with the same
        // stable key every time or the update will not install over the previous build.
        getByName("debug") {
            if (signingReady) signingConfig = signingConfigs.getByName("amaan")
        }
        // R8 + resource shrinking keeps the installable APK small enough to send over a chat app.
        getByName("release") {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            if (signingReady) signingConfig = signingConfigs.getByName("amaan")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
    buildFeatures {
        compose = true
        // Settings reads BuildConfig.RELAY_URL and BuildConfig.DEBUG to decide whether the relay
        // address may be edited at all.
        buildConfig = true
    }
    testOptions {
        unitTests.isReturnDefaultValues = true
        // Roborazzi needs real Android resources to render the app's own screens.
        unitTests.isIncludeAndroidResources = true
        unitTests.all { it.systemProperty("roborazzi.test.record", "true") }
    }
}

dependencies {
    implementation(platform("androidx.compose:compose-bom:2025.10.00"))
    implementation("androidx.activity:activity-compose:1.11.0")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.9.4")
    implementation("androidx.lifecycle:lifecycle-service:2.9.4")
    implementation("com.google.android.gms:play-services-location:21.3.0")
    implementation("androidx.camera:camera-core:1.4.1")
    implementation("androidx.camera:camera-camera2:1.4.1")
    implementation("androidx.camera:camera-lifecycle:1.4.1")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    // Periodic restart path used when the exact-alarm permission is refused (see GuardRevive.kt).
    implementation("androidx.work:work-runtime-ktx:2.10.0")
    debugImplementation("androidx.compose.ui:ui-tooling")
    testImplementation("junit:junit:4.13.2")
    testImplementation("androidx.test:core-ktx:1.6.1")
    testImplementation("org.robolectric:robolectric:4.15.1")
    testImplementation("io.github.takahirom.roborazzi:roborazzi:1.43.1")
    testImplementation("io.github.takahirom.roborazzi:roborazzi-compose:1.43.1")
    testImplementation("androidx.compose.ui:ui-test-junit4")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
    testImplementation("org.json:json:20240303")
}
