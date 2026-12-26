import java.util.Base64

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}
// Stable release signing (Sector E): when KEYSTORE_PATH / KEYSTORE_PASSWORD /
// KEY_ALIAS / KEY_PASSWORD are present in the environment (CI secrets, decoded
// by the workflow), both build types are signed with that one keystore so
// updates install over previous versions. When they are absent (local dev,
// CI before secrets are added) nothing changes: the default debug signing
// is used. Never commit a keystore or passwords; see .gitignore.
val signingKeystorePath = providers.environmentVariable("KEYSTORE_PATH").orNull
val signingKeystorePassword = providers.environmentVariable("KEYSTORE_PASSWORD").orNull
val signingKeyAlias = providers.environmentVariable("KEY_ALIAS").orNull
val signingKeyPassword = providers.environmentVariable("KEY_PASSWORD").orNull
val hasStableSigning = !signingKeystorePath.isNullOrBlank() &&
    !signingKeystorePassword.isNullOrBlank() &&
    !signingKeyAlias.isNullOrBlank() &&
    !signingKeyPassword.isNullOrBlank() &&
    file(signingKeystorePath ?: "").isFile

android {
    namespace = "app.telecloud.cloud"
    compileSdk = 36
    defaultConfig {
        applicationId = "app.telecloud.cloud"
        minSdk = 26
        targetSdk = 34
        versionCode = 12
        versionName = "0.4.6"
        ndk { abiFilters += listOf("arm64-v8a") }
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        buildConfigField("String", "TELEGRAM_API_ID", "\"${providers.environmentVariable("TELEGRAM_API_ID").orElse("0").get()}\"")
        buildConfigField("String", "TELEGRAM_API_HASH", "\"${providers.environmentVariable("TELEGRAM_API_HASH").orElse("").get()}\"")
    }
    signingConfigs {
        if (hasStableSigning) {
            create("stable") {
                storeFile = file(signingKeystorePath!!)
                storePassword = signingKeystorePassword
                keyAlias = signingKeyAlias
                keyPassword = signingKeyPassword
            }
        }
    }
    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            if (hasStableSigning) signingConfig = signingConfigs.getByName("stable")
        }
        // CI currently ships the debug build type; sign it with the stable
        // key too when present so its updates install over previous builds.
        debug {
            if (hasStableSigning) signingConfig = signingConfigs.getByName("stable")
        }
    }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    kotlinOptions { jvmTarget = "17" }
    buildFeatures { compose = true; buildConfig = true }
    packaging { jniLibs { useLegacyPackaging = true } }
}
dependencies {
    implementation(platform("androidx.compose:compose-bom:2025.10.00"))
    implementation("androidx.activity:activity-compose:1.12.0")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.10.0")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.10.0")
    implementation("androidx.core:core-ktx:1.17.0")
    implementation("androidx.annotation:annotation:1.9.1")
    implementation("androidx.documentfile:documentfile:1.1.0")
    implementation("androidx.work:work-runtime-ktx:2.10.0")
    implementation("com.google.mlkit:face-detection:16.1.7")
    implementation("org.apache.commons:commons-compress:1.28.0")
    implementation("org.tukaani:xz:1.10")
    implementation("com.github.junrar:junrar:7.5.5")
    debugImplementation("androidx.compose.ui:ui-tooling")
    testImplementation("junit:junit:4.13.2")
}


// Decode the supplied TeleCloud artwork into Android launcher resources before resource processing.
val decodeLauncherIcon by tasks.registering {
    doLast {
        val encoded = file("src/main/launcher/teledrive_logo.webp.b64")
        if (!encoded.isFile) throw GradleException("Missing launcher artwork: ${encoded.path}")
        val imageBytes = Base64.getDecoder().decode(encoded.readText().trim())
        listOf(
            file("src/main/res/mipmap-nodpi/ic_launcher.webp"),
            file("src/main/res/drawable-nodpi/ic_launcher_foreground.webp"),
            file("src/main/res/drawable-nodpi/telecloud_logo.webp")
        ).forEach { output ->
            output.parentFile.mkdirs()
            output.writeBytes(imageBytes)
        }
    }
}
tasks.named("preBuild").configure { dependsOn(decodeLauncherIcon) }

// Decode bundled Manrope font files (OFL, see assets/licenses/MANROPE-OFL.txt)
// from base64 text so the repository stays text-only.
val decodeManropeFonts by tasks.registering {
    doLast {
        listOf("regular", "medium", "semibold", "bold", "extrabold").forEach { weight ->
            val encoded = file("src/main/fonts/manrope_$weight.ttf.b64")
            if (!encoded.isFile) throw GradleException("Missing Manrope font: ${encoded.path}")
            val output = file("src/main/res/font/manrope_$weight.ttf")
            output.parentFile.mkdirs()
            output.writeBytes(Base64.getDecoder().decode(encoded.readText().replace("\\s".toRegex(), "")))
        }
    }
}
tasks.named("preBuild").configure { dependsOn(decodeManropeFonts) }
