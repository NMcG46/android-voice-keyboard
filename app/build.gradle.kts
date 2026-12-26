plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.kafkasl.phonewhisper"
    compileSdk = 36
    // The same as in :keyboard. Without it the build can't remove debug data, and the app grows by 13 MB on the phone.
    ndkVersion = "28.0.13004108"

    defaultConfig {
        applicationId = "app.holdtotalk"
        minSdk = 30
        // Android 17 only lets an app update itself silently when this is 35 or higher.
        targetSdk = 35
        versionCode = (System.getenv("VERSION_CODE") ?: "1").toInt()
        versionName = "1.$versionCode"
        buildConfigField(
            "String", "UPDATE_URL",
            "\"https://raw.githubusercontent.com/NMcG46/android-voice-keyboard/updates/latest.json\""
        )

        // -PemulatorAbi=x86_64 makes a build for a simulated phone. The on-phone speech engine is left out of it.
        ndk { abiFilters += (findProperty("emulatorAbi") as String? ?: "arm64-v8a") }
    }

    // Compressed engine files keep the install and every update small.
    packaging {
        jniLibs { useLegacyPackaging = true }
        // Leftovers of libraries that nothing reads on a phone.
        resources.excludes += setOf("org/apache/commons/codec/language/**", "META-INF/androidx/**", "META-INF/*.version",
            "kotlin/**.kotlin_builtins", "DebugProbesKt.bin")
    }

    buildFeatures { buildConfig = true }

    // Without this the keyboard's settings screens would triple the download.
    buildTypes.getByName("release") {
        isMinifyEnabled = true
        isShrinkResources = true
        proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
    }

    // The signing key is passed in from outside and never kept in this repository.
    val keystore = System.getenv("KEYSTORE_FILE")
    if (keystore != null) {
        signingConfigs.create("release") {
            storeFile = file(keystore)
            storePassword = System.getenv("KEYSTORE_PASSWORD")
            keyAlias = "release"
            keyPassword = System.getenv("KEYSTORE_PASSWORD")
        }
        buildTypes.getByName("release") { signingConfig = signingConfigs.getByName("release") }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    @Suppress("DEPRECATION")
    kotlinOptions { jvmTarget = "17" }

    testOptions { unitTests { isIncludeAndroidResources = true; isReturnDefaultValues = true } }
}

dependencies {
    implementation(project(":voice"))
    implementation(project(":keyboard"))
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("androidx.activity:activity-ktx:1.8.2")
    implementation("androidx.dynamicanimation:dynamicanimation:1.0.0")
    implementation("com.google.android.material:material:1.12.0")
    implementation("org.apache.commons:commons-compress:1.27.1")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.14.1")
    testImplementation("androidx.test:core:1.6.1")
    testImplementation("org.json:json:20240303")
    testImplementation("com.squareup.okhttp3:mockwebserver:4.12.0")
}

// The About page shows the license texts, so they travel inside the app.
val licenseTexts = tasks.register<Sync>("licenseTexts") {
    from(rootProject.file("licenses"))
    from(rootProject.file("LICENSE")) { rename { "Hold-to-Talk-GPL-3.txt" } }
    from(rootProject.file("swipe/LICENSE")) { rename { "LeanType-Swipe-Plugin-MIT.txt" } }
    into(layout.buildDirectory.dir("generated/licenses/licenses"))
}
android.sourceSets["main"].assets.srcDir(layout.buildDirectory.dir("generated/licenses"))
tasks.named("preBuild") { dependsOn(licenseTexts) }
