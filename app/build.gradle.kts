import java.net.URI
import java.security.MessageDigest

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.roborazzi)
}

val sherpaOnnxVersion = "2.0.4"
val sherpaOnnxAarUrl =
    "https://github.com/k2-fsa/sherpa-onnx/releases/download/v$sherpaOnnxVersion/sherpa-onnx-$sherpaOnnxVersion.aar"
val sherpaOnnxSha256 = "1a0408dd0b315e20c2f7a340476c56e5581e923f44e0dc38e9f7750640905efc"
val sherpaOnnxAarFile = layout.projectDirectory.file("libs/sherpa-onnx-$sherpaOnnxVersion.aar").asFile

val downloadSherpaOnnx by tasks.registering {
    group = "setup"
    description = "Downloads and SHA-256 verifies sherpa-onnx-$sherpaOnnxVersion.aar into app/libs/."
    outputs.file(sherpaOnnxAarFile)

    doLast {
        fun sha256(file: File): String {
            val digest = MessageDigest.getInstance("SHA-256")
            file.inputStream().use { input ->
                val buf = ByteArray(64 * 1024)
                while (true) {
                    val read = input.read(buf)
                    if (read <= 0) break
                    digest.update(buf, 0, read)
                }
            }
            return digest.digest().joinToString("") { "%02x".format(it) }
        }

        if (sherpaOnnxAarFile.exists() && sha256(sherpaOnnxAarFile) == sherpaOnnxSha256) {
            return@doLast
        }

        sherpaOnnxAarFile.parentFile.mkdirs()
        val tmpFile = File(sherpaOnnxAarFile.parentFile, "${sherpaOnnxAarFile.name}.part")
        URI(sherpaOnnxAarUrl).toURL().openStream().use { input ->
            tmpFile.outputStream().use { output ->
                input.copyTo(output)
            }
        }
        val actualHash = sha256(tmpFile)
        if (actualHash != sherpaOnnxSha256) {
            tmpFile.delete()
            error("SHA-256 mismatch for sherpa-onnx-$sherpaOnnxVersion.aar: expected $sherpaOnnxSha256, got $actualHash")
        }
        if (!tmpFile.renameTo(sherpaOnnxAarFile)) {
            tmpFile.copyTo(sherpaOnnxAarFile, overwrite = true)
            tmpFile.delete()
        }
    }
}

tasks.named("preBuild") {
    dependsOn(downloadSherpaOnnx)
}

android {
    namespace = "org.openwhisperflow.app"
    compileSdk = 35

    defaultConfig {
        applicationId = "org.openwhisperflow.app"
        minSdk = 26
        targetSdk = 35
        versionCode = 1
        versionName = "0.1.0"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    buildFeatures {
        compose = true
    }

    testOptions {
        unitTests {
            isIncludeAndroidResources = true
            all {
                it.systemProperty("robolectric.pixelCopyRenderMode", "hardware")
            }
        }
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }
}

dependencies {
    implementation(files(sherpaOnnxAarFile))

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    implementation(libs.kotlinx.coroutines.android)

    debugImplementation(libs.androidx.compose.ui.tooling)
    debugImplementation(libs.androidx.compose.ui.test.manifest)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.robolectric)
    testImplementation(platform(libs.androidx.compose.bom))
    testImplementation(libs.androidx.compose.ui.test.junit4)
    testImplementation(libs.roborazzi)
    testImplementation(libs.roborazzi.compose)
    testImplementation(libs.roborazzi.junit.rule)
}
