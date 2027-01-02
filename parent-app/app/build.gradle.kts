import java.util.Properties
import java.io.FileInputStream

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

// Signing material comes from the environment (CI) or from keystore.properties on the machine that
// builds. Neither is committed. Without it the build is debug-signed, which cannot update a real
// install: Android refuses an APK whose signature differs from the installed one.
val localSigning = Properties().apply {
    val f = rootProject.file("keystore.properties")
    if (f.exists()) FileInputStream(f).use { load(it) }
}

fun signingValue(envName: String, propName: String): String? =
    (System.getenv(envName) ?: localSigning.getProperty(propName))?.takeIf { it.isNotBlank() }

val parentKeyStorePath = signingValue("AMAAN_PARENT_KEYSTORE_PATH", "parentStoreFile")
val parentKeyStorePassword = signingValue("AMAAN_PARENT_STORE_PASSWORD", "parentStorePassword")
val parentKeyAliasValue = signingValue("AMAAN_PARENT_KEY_ALIAS", "parentKeyAlias")
val parentKeyPasswordValue = signingValue("AMAAN_PARENT_KEY_PASSWORD", "parentKeyPassword")
val parentSigningReady = parentKeyStorePath != null && parentKeyStorePassword != null &&
    parentKeyAliasValue != null && parentKeyPasswordValue != null && file(parentKeyStorePath).exists()

android {
    namespace = "com.amaan.parent"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.amaan.parent"
        minSdk = 26
        targetSdk = 36
        versionCode = 14
        versionName = "1.3.2"
        resourceConfigurations += listOf("ar", "en")

        // Optional single-ABI build for a small installable APK:
        //   ./gradlew :app:assembleRelease -PabiFilter=arm64-v8a -PdebugSignRelease=true
        (findProperty("abiFilter") as String?)?.let { abi ->
            ndk { abiFilters += abi.split(",") }
        }
    }

    signingConfigs {
        if (parentSigningReady) {
            create("amaan") {
                storeFile = file(parentKeyStorePath!!)
                storePassword = parentKeyStorePassword
                keyAlias = parentKeyAliasValue
                keyPassword = parentKeyPasswordValue
            }
        }
    }

    buildTypes {
        debug {
            isMinifyEnabled = false
            if (parentSigningReady) signingConfig = signingConfigs.getByName("amaan")
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            if (parentSigningReady) signingConfig = signingConfigs.getByName("amaan")
            // Only for handing a test build to a phone; a real release needs your own keystore.
            if (findProperty("debugSignRelease") == "true") {
                signingConfig = signingConfigs.getByName("debug")
            }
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
    }
    testOptions {
        unitTests.isIncludeAndroidResources = true
    }
    packaging {
        resources.excludes += setOf("/META-INF/{AL2.0,LGPL2.1}")
        // Compress the MapLibre native libraries: a smaller APK matters more than a slightly
        // faster install for a side-loaded app.
        jniLibs.useLegacyPackaging = true
    }
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2024.09.03")
    implementation(composeBom)

    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.activity:activity-compose:1.9.2")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.6")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.6")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.6")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")

    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("org.maplibre.gl:android-sdk:11.13.5")

    // No ui-tooling in the shipped debug APK: it is several MB of dex and this app has no
    // @Preview screens. Add it back locally if you want the inspector.

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
    // Screenshot tests: render Compose screens on the JVM (no emulator needed).
    testImplementation("org.robolectric:robolectric:4.14.1")
    testImplementation("androidx.test.ext:junit:1.2.1")
    testImplementation("androidx.compose.ui:ui-test-junit4")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
}
