plugins {
    id("com.android.library")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.serialization")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.kotlin.plugin.parcelize")
}

android {
    namespace = "helium314.keyboard.latin"
    compileSdk = 36
    ndkVersion = "28.0.13004108"

    defaultConfig {
        minSdk = 28
        consumerProguardFiles("consumer-rules.pro")
        // phones use arm64; -PemulatorAbi=x86_64 is for trying the app on a computer
        ndk { abiFilters += (findProperty("emulatorAbi") as String?) ?: "arm64-v8a" }
        val versionCode = System.getenv("VERSION_CODE") ?: "1"
        // LeanType converts the settings of its own versions up to 4460. Counting from far above keeps it off ours.
        buildConfigField("int", "VERSION_CODE", "${1_000_000 + versionCode.toInt()}")
        buildConfigField("String", "VERSION_NAME", "\"1.$versionCode\"")
        buildConfigField("String", "BETA_SUFFIX", "\"\"")
        buildConfigField("String", "APPLICATION_ID", "\"app.holdtotalk\"")
        buildConfigField("String", "FLAVOR", "\"standard\"")
        buildConfigField("boolean", "LITE", "true")
        // for GIFs, free from partner.klipy.com. It is not in the code; without it the keyboard has no GIF button
        buildConfigField("String", "KLIPY_KEY", "\"${System.getenv("KLIPY_KEY").orEmpty()}\"")
    }

    externalNativeBuild { ndkBuild { path = file("src/main/jni/Android.mk") } }

    buildFeatures {
        viewBinding = true
        buildConfig = true
        compose = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
        isCoreLibraryDesugaringEnabled = false
    }
    @Suppress("DEPRECATION")
    kotlinOptions { jvmTarget = "17" }

    // The tests simulate several Android versions at once, which needs more than the usual 512 MB.
    testOptions { targetSdk = 35; unitTests { isIncludeAndroidResources = true; all { it.maxHeapSize = "2g"; it.maxParallelForks = 2
        // a folder with the typing engine built for this computer (tools/words/engine.sh), for SuggestQualityTest
        System.getenv("KEYBOARD_ENGINE")?.let { dir -> it.jvmArgs("-Djava.library.path=$dir") } } } }
    lint { abortOnError = false; checkReleaseBuilds = false }
}

dependencies {
    implementation(project(":swipe"))
    implementation("androidx.core:core-ktx:1.16.0")
    implementation("androidx.recyclerview:recyclerview:1.4.0")
    implementation("androidx.autofill:autofill:1.3.0")
    implementation("androidx.viewpager2:viewpager2:1.1.0")
    implementation("androidx.emoji2:emoji2:1.4.0")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.9.0")
    implementation(platform("androidx.compose:compose-bom:2025.11.01"))
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.navigation:navigation-compose:2.9.6")
    implementation("sh.calvin.reorderable:reorderable:2.4.3")
    implementation("com.github.skydoves:colorpicker-compose:1.1.3")
    implementation("androidx.graphics:graphics-path:1.1.0")

    testImplementation(kotlin("test"))
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.mockito:mockito-core:5.17.0")
    testImplementation("org.robolectric:robolectric:4.14.1")
    testImplementation("androidx.test:runner:1.6.2")
    testImplementation("androidx.test:core:1.6.1")
    testImplementation("androidx.test.ext:junit:1.1.5")
    testImplementation("androidx.compose.ui:ui-test-junit4")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
}
