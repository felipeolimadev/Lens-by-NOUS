plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ksp)
    id("ee.schimke.composeai.preview") version "0.19.17"
}

composePreview {
    variant.set("debug")
    sdkVersion.set(35)
}

val ciKeystorePath = providers.environmentVariable("NOUS_SIGNING_KEYSTORE_PATH").orNull
val ciKeystorePassword = providers.environmentVariable("NOUS_SIGNING_STORE_PASSWORD").orNull
val ciKeyAlias = providers.environmentVariable("NOUS_SIGNING_KEY_ALIAS").orNull
val ciKeyPassword = providers.environmentVariable("NOUS_SIGNING_KEY_PASSWORD").orNull
val ciSigningEnabled = listOf(ciKeystorePath, ciKeystorePassword, ciKeyAlias, ciKeyPassword)
    .all { !it.isNullOrBlank() }
val signingRequired = providers.environmentVariable("GITHUB_ACTIONS").orNull == "true" || gradle.startParameter.taskNames.any { it.substringAfterLast(':').let { name -> name.startsWith("assemble") || name.startsWith("bundle") || name.startsWith("install") || name.startsWith("package") || name == "build" } }
require(!signingRequired || ciSigningEnabled) { "NOUS unified signing credentials are required for APK builds" }
require(!ciSigningEnabled || file(requireNotNull(ciKeystorePath)).isFile) { "NOUS signing keystore missing" }

val nousCi = providers.environmentVariable("GITHUB_ACTIONS").orNull == "true"
val nousRun = providers.environmentVariable("GITHUB_RUN_NUMBER").orNull?.toLongOrNull()
val nousAttempt = providers.environmentVariable("GITHUB_RUN_ATTEMPT").orNull?.toLongOrNull()
val nousCode = if (nousCi) {
    require(nousRun != null && nousRun in 1L..2_099_999L && nousAttempt != null && nousAttempt in 1L..999L)
    (requireNotNull(nousRun) * 1000 + requireNotNull(nousAttempt)).toInt()
} else providers.gradleProperty("nousLocalVersionCode").orNull?.toInt() ?: 1
val nousName = if (nousCi) "1.0.0-ci.$nousRun.$nousAttempt" else "1.0.0-local"

android {
    namespace = "com.nous.camera"
    buildFeatures {
        buildConfig = true
    }
    compileSdk = 37

    defaultConfig {
        applicationId = "com.nous.camera"
        // Shared NOUS AAR declares API 31 as its minimum.
        minSdk = 31
        targetSdk = 36
        versionCode = nousCode
        versionName = nousName

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        externalNativeBuild {
            cmake {
                cppFlags += listOf("-std=c++20", "-O3")
                providers.environmentVariable("NOUS_CCACHE").orNull?.let { launcher ->
                    arguments += listOf("-DCMAKE_CXX_COMPILER_LAUNCHER=$launcher", "-DCMAKE_C_COMPILER_LAUNCHER=$launcher")
                }
            }
        }
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }

    signingConfigs {
        if (ciSigningEnabled) {
            create("ciDebug") {
                storeFile = file(ciKeystorePath!!)
                storeType = "PKCS12"
                storePassword = ciKeystorePassword!!
                keyAlias = ciKeyAlias!!
                keyPassword = ciKeyPassword!!
            }
        }
    }

    buildTypes {
        getByName("debug") {
            ndk {
                // Emulator-only build: regular distributable debug APK remains ARM64.
                abiFilters += if (providers.environmentVariable("NOUS_PHOTO_BENCHMARK_X86").orNull == "true") "x86_64" else "arm64-v8a"
            }
            if (ciSigningEnabled) {
                signingConfig = signingConfigs.getByName("ciDebug")
            }
        }
        release {
            if (ciSigningEnabled) signingConfig = signingConfigs.getByName("ciDebug")
            optimization {
                enable = true
                packageScope = setOf("androidx.**", "kotlin.**", "kotlinx.**")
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

    buildFeatures {
        compose = true
    }

    androidResources {
        noCompress += listOf("tflite", "onnx")
    }

    testOptions {
        unitTests.isIncludeAndroidResources = true
    }
}

val nousPin = groovy.json.JsonSlurper().parse(rootProject.file("gradle/nous-design-system.lock.json")) as Map<*, *>
val nousVersion = nousPin["version"] as String

dependencies {
    implementation("com.felipeserver.nous:designsystem:$nousVersion")
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.ktx)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.activity.compose)

    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons.extended)
    implementation(libs.androidx.compose.material3.adaptive)

    implementation(libs.androidx.navigation3.runtime)
    implementation(libs.androidx.navigation3.ui)
    implementation(libs.androidx.lifecycle.viewmodel.navigation3)

    implementation(libs.kotlinx.serialization.json)
    implementation(libs.kotlinx.coroutines.android)

    implementation(libs.room.runtime)
    implementation(libs.room.ktx)
    ksp(libs.room.compiler)
    implementation(libs.androidx.datastore.preferences)
    implementation(libs.androidx.exifinterface)

    implementation(libs.androidx.camera.core)
    implementation(libs.androidx.camera.camera2)
    implementation(libs.androidx.camera.lifecycle)
    implementation("androidx.camera:camera-extensions:1.5.1")
    implementation(libs.androidx.camera.view)
    implementation(libs.androidx.camera.mlkit.vision)

    implementation(libs.mlkit.face.detection)
    implementation(libs.opencv)
    implementation(libs.litert)
    implementation(libs.litert.gpu)
    implementation(libs.onnxruntime.android)
    implementation(libs.coil.compose)

    testImplementation(libs.junit)
    testImplementation(libs.google.truth)
    testImplementation(libs.kotlinx.coroutines.test)

    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(libs.androidx.espresso.core)
    androidTestImplementation(libs.google.truth)
    androidTestImplementation(libs.kotlinx.coroutines.test)

    debugImplementation(libs.androidx.compose.ui.tooling)
    debugImplementation(libs.androidx.compose.ui.test.manifest)
}
