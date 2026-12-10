plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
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


val nousRun = providers.environmentVariable("GITHUB_RUN_NUMBER").orNull?.toLongOrNull()
val nousAttempt = providers.environmentVariable("GITHUB_RUN_ATTEMPT").orNull?.toLongOrNull()
val nousCode = if (nousRun != null && nousAttempt != null) {
    require(nousRun in 1L..2_099_999L && nousAttempt in 1L..999L)
    (nousRun * 1000 + nousAttempt).toInt()
} else 1

android {
    namespace = "com.nous.camera.next"
    compileSdk = 37
    defaultConfig {
        applicationId = "com.nous.camera.next"
        minSdk = 31
        targetSdk = 36
        versionCode = nousCode
        versionName = if (nousRun != null) "0.0.1-m0-ci.$nousRun.$nousAttempt" else "0.0.1-m0"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
    buildFeatures { compose = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    // Separate application ID, same verified universal NOUS signer.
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
            if (ciSigningEnabled) signingConfig = signingConfigs.getByName("ciDebug")
        }
    }
}

androidComponents {
    beforeVariants(selector().withBuildType("release")) { it.enable = false }
}

val nousPin = groovy.json.JsonSlurper().parse(rootProject.file("gradle/nous-design-system.lock.json")) as Map<*, *>
dependencies {
    implementation("com.felipeserver.nous:designsystem:${nousPin["version"]}")
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.core.ktx)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.ui.tooling.preview)
    debugImplementation(libs.androidx.compose.ui.tooling)
    testImplementation(libs.junit)
}
