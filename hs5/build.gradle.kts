plugins {
    id("com.android.library")
}

android {
    namespace = "com.carup.car.hs5"
    compileSdk {
        version = release(37)
    }

    defaultConfig {
        minSdk = 28
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation("com.github.mwiede:jsch:0.2.21")
    testImplementation(libs.junit)
}
