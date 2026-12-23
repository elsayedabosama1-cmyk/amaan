plugins {
      id("com.android.application")
          id("org.jetbrains.kotlin.android")
              id("org.jetbrains.kotlin.plugin.compose")
}

android {
      namespace = "com.amaan.parent"
      compileSdk = 35

      defaultConfig {
                applicationId = "com.amaan.parent"
                minSdk = 26
                targetSdk = 35
                versionCode = 7
                versionName = "1.1.6"
                resourceConfigurations += listOf("ar", "en")

                        // Optional single-ABI build for a small installable APK:
                                //   ./gradlew :app:assembleRelease -PabiFilter=arm64-v8a -PdebugSignRelease=true
                                        (findProperty("abiFilter") as String?)?.let { abi ->
                                                      ndk { abiFilters += abi.split(",") }
                                        }
      }

          buildTypes {
                    debug {
                                  isMinifyEnabled = false
                    }
                            release {
                                          isMinifyEnabled = true
                                          isShrinkResources = true
                                          proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
                                                      // Only for handing a test build to a phone; a real release needs your own keystore.
                                                                  if (findProperty("debugSignRelease") == "true") {
                                                                            
