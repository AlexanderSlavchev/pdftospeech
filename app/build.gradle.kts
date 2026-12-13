plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "bg.pdftospeech"
    compileSdk = 36

    defaultConfig {
        applicationId = "bg.pdftospeech"
        minSdk = 26
        targetSdk = 36
        versionCode = 13
        versionName = "0.10.2"
        ndk {
            // The speech runtime ships native code per processor type; phones are ARM.
            abiFilters += listOf("arm64-v8a", "armeabi-v7a")
            // -PemulatorAbi adds the processor type of desktop emulators, for running the device tests.
            if (project.hasProperty("emulatorAbi")) abiFilters += "x86_64"
        }
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    // The neural voice models, downloaded by the root project's downloadBgmttsModels task.
    sourceSets["main"].assets.srcDir(rootProject.layout.projectDirectory.dir("models"))

    buildTypes {
        release {
            isMinifyEnabled = false
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlin {
        jvmToolchain(21)
        compilerOptions {
            jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
        }
    }
    buildFeatures {
        compose = true
    }
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2025.06.01")
    implementation(composeBom)
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.material:material-icons-core")
    implementation("androidx.activity:activity-compose:1.10.1")
    implementation("androidx.core:core-ktx:1.16.0")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.9.1")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.9.1")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
    implementation("com.tom-roush:pdfbox-android:2.0.27.0")
    implementation(project(":bgmtts"))
    // Text recognition for scanned PDFs and photographed pages (Tesseract; the only offline engine that reads Cyrillic).
    implementation("com.github.adaptech-cz.Tesseract4Android:tesseract4android:4.8.0")
    // Google's page scanner: camera with automatic cropping and straightening of pages.
    implementation("com.google.android.gms:play-services-mlkit-document-scanner:16.0.0")
    implementation("com.microsoft.onnxruntime:onnxruntime-android:${rootProject.extra["onnxVersion"]}")

    testImplementation("junit:junit:4.13.2")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    androidTestImplementation("androidx.test:runner:1.6.2")
}

tasks.named("preBuild") {
    dependsOn(rootProject.tasks.named("downloadBgmttsModels"), rootProject.tasks.named("downloadOcrData"))
}
