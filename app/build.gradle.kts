import java.net.URI
import java.security.MessageDigest

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.roborazzi)
}

fun fileSha256(file: File): String {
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

fun downloadVerified(url: String, target: File, expectedSha256: String) {
    if (target.exists() && fileSha256(target) == expectedSha256) return
    target.parentFile.mkdirs()
    val tmpFile = File(target.parentFile, "${target.name}.part")
    URI(url).toURL().openStream().use { input ->
        tmpFile.outputStream().use { output ->
            input.copyTo(output)
        }
    }
    val actualHash = fileSha256(tmpFile)
    if (actualHash != expectedSha256) {
        tmpFile.delete()
        error("SHA-256 mismatch for ${target.name}: expected $expectedSha256, got $actualHash")
    }
    if (!tmpFile.renameTo(target)) {
        tmpFile.copyTo(target, overwrite = true)
        tmpFile.delete()
    }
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
        downloadVerified(sherpaOnnxAarUrl, sherpaOnnxAarFile, sherpaOnnxSha256)
    }
}

val ortHeadersVersion = "1.28.2"
val ortHeadersUrl =
    "https://github.com/microsoft/onnxruntime/releases/download/v$ortHeadersVersion/onnxruntime-linux-x64-$ortHeadersVersion.tgz"
val ortHeadersSha256 = "d7209b8751b27b862b0c76332c2e20e203396edb5dab700ecf4bb485cf147415"
val ortArchiveFile = layout.buildDirectory.file("ort-cache/onnxruntime-linux-x64-$ortHeadersVersion.tgz")
val ortHeadersDir = layout.buildDirectory.dir("ort-headers")

val downloadOrtHeaders by tasks.registering {
    group = "setup"
    description = "Downloads and SHA-256 verifies ONNX Runtime v$ortHeadersVersion C API headers into app/build/ort-headers/."
    outputs.dir(ortHeadersDir)

    doLast {
        val archive = ortArchiveFile.get().asFile
        val outDir = ortHeadersDir.get().asFile
        val marker = File(outDir, "onnxruntime_c_api.h")
        if (marker.exists() && fileSha256(marker) == "b69a133143c0da61782b2b02cc8a620d21ac139231fd211719776d10385135c1") {
            return@doLast
        }
        downloadVerified(ortHeadersUrl, archive, ortHeadersSha256)
        outDir.mkdirs()
        copy {
            from(tarTree(resources.gzip(archive))) {
                include("onnxruntime-linux-x64-$ortHeadersVersion/include/*.h")
                eachFile {
                    path = name
                }
                includeEmptyDirs = false
            }
            into(outDir)
        }
    }
}

val bundleDefaultModel = (findProperty("bundleDefaultModel") as String?)?.toBooleanStrictOrNull() ?: false
val bundleAutocorrectModel = (findProperty("bundleAutocorrectModel") as String?)?.toBooleanStrictOrNull() ?: false
val bundledModelRepo = "Sporer/sherpa-onnx-cohere-transcribe-2.0-nano-int4"
val bundledModelDir = layout.projectDirectory.dir("src/main/assets/models/cohere-nano-int4").asFile
val bundledModelFiles = mapOf(
    "encoder.onnx" to "fe9533c8ca1751a387f953dee23630b93af3a4200753e8c9adc024fb8d13f8c2",
    "encoder.onnx.data" to "11578f6b291907a062353bdd0fdfb96d68bf12283b007d9638e5fbd0ae24d984",
    "decoder.onnx" to "f0db3d94f839be3df57a68ae9141d5581b9ce3925abc3af9a5ff1d7cdffaa8ba",
    "decoder.onnx.data" to "d920308c540eda9bbd5b704ceb0abfc4bc89c8621c86903418baf24c3a786369",
    "tokens.txt" to "21ab6cd6f8e45f78021764f2e904e66434ff3a82508463a7f0a218eada320899",
)
val bundledAutocorrectRepo = "vikasghodke/quietchip-grammar-coedit-small-onnx"
val bundledAutocorrectDir =
    layout.projectDirectory.dir("src/main/assets/models/quietchip-grammar-coedit-small-onnx").asFile
val bundledAutocorrectFiles = mapOf(
    "onnx/encoder_model_quantized.onnx" to "e0702900abf4fa905feae13ba67e6a0b5229170add10b78067482ecbad97d203",
    "onnx/decoder_model_merged_quantized.onnx" to "bd7fb9b85b603faf4056399433a901a8afde0fe118319b85b7b82e5e7a6822a9",
    "tokenizer.json" to "4d4b21a8cc7c0407dafd8ac6215269cd05c8e49a521c3580479b567879526160",
    "config.json" to "f8045e716db6684883b20b6274c39cf59e6e84c148542d33c6d01de7574b6b18",
    "generation_config.json" to "e6bacb7faf7c3268de56b772c5b53f926545e0507686216bee531d2abc997fba",
)

val downloadBundledDefaultModel by tasks.registering {
    group = "setup"
    description = "Downloads default Cohere Transcribe 2.0 Nano int4 model (and optional CoEdIT-small autocorrect model when -PbundleAutocorrectModel=true)."
    onlyIf { bundleDefaultModel || bundleAutocorrectModel }
    outputs.dir(bundledModelDir)

    doLast {
        if (bundleDefaultModel) {
            bundledModelFiles.forEach { (name, sha256) ->
                val url = "https://huggingface.co/$bundledModelRepo/resolve/main/$name"
                downloadVerified(url, File(bundledModelDir, name), sha256)
            }
        }
        if (bundleAutocorrectModel) {
            bundledAutocorrectFiles.forEach { (name, sha256) ->
                val url = "https://huggingface.co/$bundledAutocorrectRepo/resolve/main/$name"
                downloadVerified(url, File(bundledAutocorrectDir, name), sha256)
            }
        }
    }
}

tasks.named("preBuild") {
    dependsOn(downloadSherpaOnnx, downloadOrtHeaders)
    if (bundleDefaultModel || bundleAutocorrectModel) {
        dependsOn(downloadBundledDefaultModel)
    }
}

tasks.matching { it.name.startsWith("configureCMake") || it.name.startsWith("buildCMake") }.configureEach {
    dependsOn(downloadOrtHeaders)
}

val includeAllAbis = (findProperty("allAbis") as String?)?.toBooleanStrictOrNull() ?: false

android {
    namespace = "org.openwhisperflow.app"
    compileSdk = 35
    ndkVersion = "27.2.12479018"

    defaultConfig {
        applicationId = "org.openwhisperflow.app"
        minSdk = 26
        targetSdk = 35
        versionCode = 1
        versionName = "0.1.0"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        buildConfigField("boolean", "BUNDLED_DEFAULT_MODEL", bundleDefaultModel.toString())
        buildConfigField("String", "BUNDLED_MODEL_ASSET_DIR", "\"models/cohere-nano-int4\"")
        buildConfigField("String", "DEFAULT_MODEL_REPO_ID", "\"$bundledModelRepo\"")
        buildConfigField("boolean", "BUNDLED_AUTOCORRECT_MODEL", bundleAutocorrectModel.toString())
        buildConfigField("String", "BUNDLED_AUTOCORRECT_ASSET_DIR", "\"models/quietchip-grammar-coedit-small-onnx\"")

        externalNativeBuild {
            cmake {
                arguments += listOf(
                    "-DORT_HEADERS_DIR=${ortHeadersDir.get().asFile.absolutePath}",
                    "-DANDROID_STL=none",
                )
            }
        }
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }

    val releaseStoreFilePath =
        (findProperty("RELEASE_STORE_FILE") as String?) ?: System.getenv("RELEASE_STORE_FILE")
    val releaseStorePassword =
        (findProperty("RELEASE_STORE_PASSWORD") as String?) ?: System.getenv("RELEASE_STORE_PASSWORD")
    val releaseKeyAlias =
        (findProperty("RELEASE_KEY_ALIAS") as String?) ?: System.getenv("RELEASE_KEY_ALIAS")
    val releaseKeyPassword =
        (findProperty("RELEASE_KEY_PASSWORD") as String?) ?: System.getenv("RELEASE_KEY_PASSWORD")
    val hasCustomReleaseKeystore = !releaseStoreFilePath.isNullOrBlank() &&
        !releaseStorePassword.isNullOrBlank() &&
        !releaseKeyAlias.isNullOrBlank() &&
        !releaseKeyPassword.isNullOrBlank()

    signingConfigs {
        if (hasCustomReleaseKeystore) {
            create("release") {
                storeFile = file(releaseStoreFilePath!!)
                storePassword = releaseStorePassword
                keyAlias = releaseKeyAlias
                keyPassword = releaseKeyPassword
            }
        }
    }

    buildTypes {
        debug {
            ndk {
                if (includeAllAbis) {
                    abiFilters += listOf("arm64-v8a", "armeabi-v7a", "x86", "x86_64")
                } else {
                    abiFilters += listOf("arm64-v8a", "x86_64")
                }
            }
        }
        release {
            isMinifyEnabled = false
            signingConfig = if (hasCustomReleaseKeystore) {
                signingConfigs.getByName("release")
            } else {
                signingConfigs.getByName("debug")
            }
            ndk {
                abiFilters += listOf("arm64-v8a")
            }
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
        buildConfig = true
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
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.activity.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons.extended)
    implementation(libs.androidx.documentfile)
    implementation(libs.androidx.security.crypto)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.okhttp)

    debugImplementation(libs.androidx.compose.ui.tooling)
    debugImplementation(libs.androidx.compose.ui.test.manifest)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.okhttp.mockwebserver)
    testImplementation(libs.robolectric)
    testImplementation(platform(libs.androidx.compose.bom))
    testImplementation(libs.androidx.compose.ui.test.junit4)
    testImplementation(libs.roborazzi)
    testImplementation(libs.roborazzi.compose)
    testImplementation(libs.roborazzi.junit.rule)
}
