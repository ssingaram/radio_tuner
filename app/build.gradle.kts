plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

// VERSION holds major.minor; the build server adds the release number.
val release = (System.getenv("RELEASE_NUMBER") ?: "0").toInt()
val baseVersion = rootProject.file("VERSION").readText().trim()
val keyFile: String? = System.getenv("SIGNING_KEY_FILE")

android {
    namespace = "com.ssingaram.radiotuner"
    compileSdk = 36
    defaultConfig {
        applicationId = "com.ssingaram.radiotuner"
        minSdk = 29
        targetSdk = 36
        versionCode = 1 + release
        versionName = "$baseVersion.$release"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
    signingConfigs {
        if (keyFile != null) create("personal") {
            storeFile = file(keyFile)
            storePassword = System.getenv("SIGNING_PASSWORD")
            keyAlias = "radiotuner"
            keyPassword = System.getenv("SIGNING_PASSWORD")
        }
    }
    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
            signingConfig = signingConfigs.findByName("personal") ?: signingConfigs.getByName("debug")
        }
    }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    buildFeatures { compose = true; buildConfig = true }
    lint { abortOnError = false }
}

dependencies {
    implementation(project(":core"))
    implementation(libs.media3.exoplayer)
    implementation(libs.media3.hls)
    implementation(libs.media3.session)
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.material3)
    implementation(libs.compose.icons)
    implementation(libs.activity.compose)
    implementation(libs.lifecycle.runtime.compose)
    implementation(libs.lifecycle.viewmodel.compose)
    implementation(libs.lifecycle.service)
    implementation(libs.coil.compose)
    implementation(libs.coil.network)
    implementation(libs.coil.svg)
    implementation(libs.coroutines.android)
    implementation(libs.coroutines.guava)
    androidTestImplementation(libs.test.runner)
    androidTestImplementation(libs.test.rules)
    androidTestImplementation(libs.test.junit)
    androidTestImplementation(libs.test.uiautomator)
}
