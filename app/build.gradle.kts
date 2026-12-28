plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kapt)
}

android {
    namespace = "app.loomix"
    compileSdk = 35

    defaultConfig {
        applicationId = "app.loomix"
        minSdk = 26
        targetSdk = 35
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        versionCode = 4
        versionName = "1.2.0"
    }

    // Release signing reads a keystore outside the repository from the environment.
    val keystore = System.getenv("LOOMIX_KEYSTORE")
    if (keystore != null) {
        signingConfigs.create("release") {
            storeFile = file(keystore)
            storePassword = System.getenv("LOOMIX_STORE_PASSWORD")
            keyAlias = System.getenv("LOOMIX_KEY_ALIAS")
            keyPassword = System.getenv("LOOMIX_KEY_PASSWORD")
        }
    }

    buildTypes {
        debug { applicationIdSuffix = ".debug" }
        release {
            if (keystore != null) signingConfig = signingConfigs.getByName("release")
        }
    }
    buildFeatures { compose = true }
    composeOptions { kotlinCompilerExtensionVersion = libs.versions.composeCompiler.get() }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}

dependencies {
    implementation(libs.work)
    implementation(libs.room)
    kapt(libs.room.compiler)
    implementation(libs.preferences)
    implementation(libs.activity)
    implementation(libs.animation)
    implementation(libs.icons)
    implementation(libs.foundation)
    implementation(libs.lifecycle.compose)
    implementation(libs.viewmodel)
    implementation(libs.coroutines)
    implementation(libs.okhttp)
    androidTestImplementation(libs.test.runner)
    androidTestImplementation(libs.test.junit)
    testImplementation(libs.junit)
    testImplementation(libs.json)
}
