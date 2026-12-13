plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

android {
    namespace = "com.green1052.dcinside"
    compileSdkVersion("android-37.1")

    defaultConfig {
        applicationId = "com.green1052.dcinside"
        minSdk = 29
        targetSdk = 37
        versionCode = 1
        versionName = "1.0.0"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            // shortcut: debug key for release, add a release signingConfig before publishing
            signingConfig = signingConfigs.getByName("debug")
            ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a") }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures.compose = true
    androidResources.localeFilters += "ko"
    dependenciesInfo {
        includeInApk = false
        includeInBundle = false
    }

    packaging.resources.merges += "META-INF/xposed/*"
    packaging.resources.excludes += listOf("META-INF/**/LICENSE*", "META-INF/*.version", "kotlin/**", "DebugProbesKt.bin")
}

dependencies {
    compileOnly(libs.libxposed.api)
    implementation(libs.libxposed.service)
    implementation(libs.dexkit)

    implementation(platform(libs.compose.bom))
    implementation(libs.miuix.ui)
    implementation(libs.miuix.preference)
    implementation(libs.miuix.icons)
    implementation(libs.activity.compose)
    implementation(libs.androidx.core.ktx)

    androidTestImplementation(libs.libxposed.api)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.junit)
}
