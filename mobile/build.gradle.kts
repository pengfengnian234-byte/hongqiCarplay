plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

android {
    namespace = "com.shilapi.xcertplay"
    compileSdk {
        version = release(37)
    }

    defaultConfig {
        applicationId = "com.carup.car"
        minSdk = 28
        targetSdk = 37
        versionCode = 742
        versionName = "2.742"
    }

    androidResources {
        noCompress += listOf("p7b", "pk8")
    }

    signingConfigs {
        create("release") {
            storeFile = file(
                providers.environmentVariable("ANDROID_KEYSTORE_PATH")
                    .getOrElse("missing-release-keystore.jks"),
            )
            storePassword = providers.environmentVariable("CARUP_KS_PASS")
                .orElse(providers.environmentVariable("ANDROID_KEYSTORE_PASSWORD"))
                .getOrElse("")
            keyAlias = providers.environmentVariable("ANDROID_KEY_ALIAS")
                .getOrElse("carup")
            keyPassword = providers.environmentVariable("CARUP_KEY_PASS")
                .orElse(providers.environmentVariable("ANDROID_KEY_PASSWORD"))
                .getOrElse("")
        }
    }

    buildTypes {
        debug {
            if (providers.environmentVariable("ANDROID_KEYSTORE_PATH").isPresent) {
                signingConfig = signingConfigs.getByName("release")
            }
        }
        release {
            // R8: minify + shrink（AGP 9 DSL）。keep 规则见 mobile/proguard-rules.pro。
            optimization {
                enable = true
            }
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
            signingConfig = signingConfigs.getByName("release")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
    buildFeatures {
        compose = true
    }
    // AGP 9 不允许在 Manifest 里直接写 android:extractNativeLibs="true"（packageDebug/packageRelease 会直接报错）。
    // 由这里生成同样的 Manifest 属性，与商家 APK 的 extractNativeLibs=true 保持一致。
    packaging {
        jniLibs {
            useLegacyPackaging = true
        }
    }
}

dependencies {
    implementation(platform(libs.androidx.compose.bom))
    implementation(project(":common"))
    implementation(project(":shared"))
    implementation(project(":hs5"))
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.app.projected)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    debugImplementation(libs.androidx.compose.ui.tooling)
}
