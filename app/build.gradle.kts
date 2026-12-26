import java.net.HttpURLConnection
import java.net.URI
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

val sherpaAar = layout.buildDirectory.file("generated/offline/sherpa-onnx-2.0.4.aar")
val sherpaAarUrl =
    "https://github.com/k2-fsa/sherpa-onnx/releases/download/v2.0.4/sherpa-onnx-2.0.4.aar"
val sherpaAarSha256 = "1a0408dd0b315e20c2f7a340476c56e5581e923f44e0dc38e9f7750640905efc"
val sherpaAarSize = 58_117_176L

fun sha256(file: java.io.File): String {
    val digest = MessageDigest.getInstance("SHA-256")
    file.inputStream().buffered().use { input ->
        val buffer = ByteArray(64 * 1024)
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            digest.update(buffer, 0, count)
        }
    }
    return digest.digest().joinToString("") { "%02x".format(it) }
}

val downloadSherpaAar by tasks.registering {
    inputs.property("url", sherpaAarUrl)
    inputs.property("sha256", sherpaAarSha256)
    outputs.file(sherpaAar)
    outputs.upToDateWhen {
        sherpaAar.get().asFile.let { it.isFile && sha256(it) == sherpaAarSha256 }
    }

    doLast {
        val output = sherpaAar.get().asFile
        output.parentFile.mkdirs()
        val temporary = Files.createTempFile(
            output.parentFile.toPath(),
            "sherpa-onnx-",
            ".part",
        )
        try {
            val connection = URI(sherpaAarUrl).toURL()
                .openConnection() as HttpURLConnection
            connection.connectTimeout = 30_000
            connection.readTimeout = 120_000
            connection.setRequestProperty("User-Agent", "Nachtsprung-build")
            try {
                check(connection.responseCode == HttpURLConnection.HTTP_OK) {
                    "sherpa-onnx download failed: HTTP ${connection.responseCode}"
                }
                connection.inputStream.use { input ->
                    Files.newOutputStream(temporary).use { destination ->
                        input.copyTo(destination)
                    }
                }
            } finally {
                connection.disconnect()
            }

            check(Files.size(temporary) == sherpaAarSize) {
                "sherpa-onnx AAR size mismatch"
            }
            check(sha256(temporary.toFile()) == sherpaAarSha256) {
                "sherpa-onnx AAR checksum mismatch"
            }
            Files.move(
                temporary,
                output.toPath(),
                StandardCopyOption.REPLACE_EXISTING,
            )
        } finally {
            Files.deleteIfExists(temporary)
        }
    }
}

android {
    namespace = "io.github.romanvrable.localskydive"
    compileSdk = 36
    ndkVersion = "29.0.13113456"

    defaultConfig {
        applicationId = "io.github.romanvrable.localskydive"
        minSdk = 31
        targetSdk = 36
        versionCode = 4
        versionName = "0.1.0-preview.4"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        ndk {
            abiFilters += "arm64-v8a"
        }
        externalNativeBuild {
            cmake {
                arguments += listOf(
                    "-DANDROID_STL=c++_shared",
                    "-DCMAKE_BUILD_TYPE=Release",
                )
            }
        }
    }

    flavorDimensions += "screenInput"
    productFlavors {
        create("picker") { dimension = "screenInput" }
        create("control") { dimension = "screenInput" }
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

    kotlin {
        compilerOptions {
            jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
        }
    }

    testOptions {
        unitTests.isIncludeAndroidResources = true
    }
    sourceSets.getByName("test").jniLibs.srcDir(layout.buildDirectory.dir("sico-host"))

    packaging {
        jniLibs.useLegacyPackaging = true
        // Built only to link ggml-opencl; the phone's vendor library is used at runtime.
        jniLibs.excludes += "**/libOpenCL.so"
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.31.6"
        }
    }
}

tasks.named("preBuild").configure {
    dependsOn(downloadSherpaAar)
}

dependencies {
    implementation(files(sherpaAar))
    implementation("androidx.core:core-ktx:1.17.0")
    implementation("androidx.activity:activity-compose:1.12.0")
    implementation(platform("androidx.compose:compose-bom:2025.10.00"))
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.9.4")

    debugImplementation("androidx.compose.ui:ui-tooling")

    testImplementation("junit:junit:4.13.2")
    // Local unit tests only get stubbed org.json from android.jar.
    testImplementation("org.json:json:20250517")
}
