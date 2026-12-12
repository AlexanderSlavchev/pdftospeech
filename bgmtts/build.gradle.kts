plugins {
    id("org.jetbrains.kotlin.jvm")
}

kotlin {
    jvmToolchain(21)
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

val onnxVersion: String by rootProject.extra

dependencies {
    // The app brings onnxruntime-android, which has the same Java API.
    compileOnly("com.microsoft.onnxruntime:onnxruntime:$onnxVersion")
    testImplementation("com.microsoft.onnxruntime:onnxruntime:$onnxVersion")
    testImplementation("junit:junit:4.13.2")
}

tasks.test {
    dependsOn(rootProject.tasks.named("downloadBgmttsModels"))
    systemProperty("bgmtts.models", rootProject.layout.projectDirectory.dir("models/bgmtts").asFile.absolutePath)
    systemProperty("bgmtts.out", layout.buildDirectory.dir("test-audio").get().asFile.absolutePath)
    maxHeapSize = "2g"
    testLogging { showStandardStreams = true }
}
