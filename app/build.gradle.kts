import java.net.URL
import java.security.MessageDigest

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
}

android {
    namespace = "com.asayman69.pixeltranscriber"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.asayman69.pixeltranscriber"
        minSdk = 26
        targetSdk = 35
        versionCode = 7
        versionName = "1.5.0"

        buildConfigField(
            "boolean",
            "BENGALI_DIAGNOSTICS",
            providers.gradleProperty("bengaliDiagnostics").getOrElse("false"),
        )

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        // Pixel 8 / Tensor G3 only (arm64-v8a). No other ABI is packaged.
        ndk {
            abiFilters += listOf("arm64-v8a")
        }
    }

    signingConfigs {
        create("release") {
            val keystorePath = System.getenv("PIXEL_TRANS_KEYSTORE")
            if (keystorePath != null) {
                storeFile = file(keystorePath)
                storePassword = System.getenv("PIXEL_TRANS_KEYSTORE_PASSWORD")
                keyAlias = System.getenv("PIXEL_TRANS_KEY_ALIAS") ?: "pixel-transcriber"
                keyPassword = System.getenv("PIXEL_TRANS_KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            // If the keystore env vars are absent, fall back to the debug
            // signing config so assembleRelease still yields an installable
            // APK. CI generates a throwaway keystore and passes it via env.
            signingConfig = if (System.getenv("PIXEL_TRANS_KEYSTORE") != null) {
                signingConfigs.getByName("release")
            } else {
                signingConfigs.getByName("debug")
            }
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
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

    packaging {
        jniLibs {
            useLegacyPackaging = true
        }
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    implementation(libs.kotlinx.coroutines.android)
    implementation("org.apache.commons:commons-compress:1.26.2") // tar.bz2 archive extraction for Parakeet
    testImplementation(libs.junit)
    debugImplementation(libs.androidx.compose.ui.tooling)
}

// ---------------------------------------------------------------------------
// sherpa-onnx native libraries (arm64-v8a only).
// The official sherpa-onnx release tarball contains prebuilt .so files under
// jniLibs/. We download it at build time (CI or local), verify its SHA-256,
// and copy only the arm64-v8a libraries into src/main/jniLibs/. The .so
// files are .gitignored: they are a build input, never committed, and no
// speech *model* is ever bundled (models are downloaded in-app).
// ---------------------------------------------------------------------------
val sherpaVersion = "1.12.29"
val sherpaTarSha256 = "e153eae6c6695df0ceb38e97a0b74ad02cbd532306cf77874c29370f6f5c54fe"
val sherpaUrl =
    "https://github.com/k2-fsa/sherpa-onnx/releases/download/v$sherpaVersion/" +
        "sherpa-onnx-v$sherpaVersion-android.tar.bz2"
val sherpaLibNames = listOf(
    "libonnxruntime.so",
    "libsherpa-onnx-c-api.so",
    "libsherpa-onnx-cxx-api.so",
    "libsherpa-onnx-jni.so"
)
val sherpaJniDir = file("src/main/jniLibs/arm64-v8a")

val downloadSherpaOnnx by tasks.registering {
    description = "Download sherpa-onnx Android arm64 native libraries (verified by SHA-256)."
    outputs.dir(sherpaJniDir)
    doLast {
        if (sherpaLibNames.all { file("$sherpaJniDir/$it").exists() }) {
            logger.lifecycle("[sherpa] arm64 native libs already present, skipping download.")
            return@doLast
        }
        val downloadDir = layout.buildDirectory.dir("downloads").get().asFile
        downloadDir.mkdirs()
        val tarFile = File(downloadDir, "sherpa-onnx-v$sherpaVersion-android.tar.bz2")
        if (!tarFile.exists()) {
            logger.lifecycle("[sherpa] Downloading $sherpaUrl")
            tarFile.outputStream().use { out ->
                URL(sherpaUrl).openStream().use { stream -> stream.copyTo(out) }
            }
        }
        val digest = MessageDigest.getInstance("SHA-256")
        tarFile.inputStream().use { input ->
            val buffer = ByteArray(1024 * 1024)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                digest.update(buffer, 0, read)
            }
        }
        val actualSha = digest.digest().joinToString("") { "%02x".format(it) }
        check(actualSha == sherpaTarSha256) {
            "sherpa-onnx tarball SHA-256 mismatch: expected $sherpaTarSha256 got $actualSha"
        }
        val extractDir = File(downloadDir, "extracted")
        extractDir.deleteRecursively()
        extractDir.mkdirs()
        copy {
            from(tarTree(tarFile))
            include("jniLibs/arm64-v8a/*.so")
            into(extractDir)
        }
        sherpaJniDir.mkdirs()
        sherpaLibNames.forEach { name ->
            val src = File(extractDir, "jniLibs/arm64-v8a/$name")
            check(src.exists()) { "Missing $name in sherpa-onnx tarball" }
            src.copyTo(File(sherpaJniDir, name), overwrite = true)
        }
        logger.lifecycle("[sherpa] Installed arm64-v8a native libs into $sherpaJniDir")
    }
}

tasks.named("preBuild") {
    dependsOn(downloadSherpaOnnx)
}
