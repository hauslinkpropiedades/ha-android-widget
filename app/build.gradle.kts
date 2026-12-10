plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

val releaseKeystorePath = System.getenv("KEYSTORE_PATH")?.takeIf { it.isNotBlank() }
val releaseKeystoreFile = if (releaseKeystorePath != null) {
    file(releaseKeystorePath)
} else {
    rootProject.file("keystore/release.jks")
}
val releaseStorePassword = System.getenv("KEYSTORE_PASSWORD")?.takeIf { it.isNotBlank() }
val releaseKeyAlias = System.getenv("KEY_ALIAS")?.takeIf { it.isNotBlank() }
val releaseKeyPassword = System.getenv("KEY_PASSWORD")?.takeIf { it.isNotBlank() }
val hasReleaseSigning = releaseKeystoreFile.exists() &&
    releaseStorePassword != null &&
    releaseKeyAlias != null &&
    releaseKeyPassword != null

android {
    namespace = "cl.hauslink.hawidget"
    compileSdk = 35

    defaultConfig {
        applicationId = "cl.hauslink.hawidget"
        minSdk = 26
        targetSdk = 35
        versionCode = project.findProperty("versionCode")?.toString()?.toIntOrNull() ?: 3
        versionName = project.findProperty("versionName")?.toString()?.takeIf { it.isNotBlank() } ?: "0.2.1"
    }

    signingConfigs {
        if (hasReleaseSigning) {
            create("release") {
                storeFile = releaseKeystoreFile
                storePassword = releaseStorePassword
                keyAlias = releaseKeyAlias
                keyPassword = releaseKeyPassword
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            signingConfig = if (hasReleaseSigning) {
                signingConfigs.getByName("release")
            } else {
                signingConfigs.getByName("debug")
            }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }
}

val publishLocalOta by tasks.registering {
    group = "distribution"
    description = "Writes version.json and copies debug APK to Home Assistant www/android-widget"
    doLast {
        val apkFile = layout.buildDirectory.file("outputs/apk/debug/app-debug.apk").get().asFile
        if (!apkFile.exists()) {
            logger.warn("publishLocalOta: APK not found at ${apkFile.absolutePath}")
            return@doLast
        }
        val targetRoot = file("\\\\HOMEASSISTANT\\config\\www")
        if (!targetRoot.exists()) {
            logger.lifecycle("publishLocalOta: Home Assistant SMB share not reachable, skipping copy.")
            return@doLast
        }
        val otaDir = file("\\\\HOMEASSISTANT\\config\\www\\android-widget")
        if (!otaDir.exists() && !otaDir.mkdirs()) {
            throw GradleException("Could not create OTA directory: ${otaDir.absolutePath}")
        }
        val targetApk = file("${otaDir.absolutePath}\\app-latest.apk")
        apkFile.copyTo(targetApk, overwrite = true)

        val vCode = android.defaultConfig.versionCode ?: 1
        val vName = android.defaultConfig.versionName ?: "0.1.0"
        val versionJson = """
            {
              "versionCode": $vCode,
              "versionName": "$vName",
              "apkUrl": "http://192.168.3.245/local/android-widget/app-latest.apk"
            }
        """.trimIndent() + "\n"
        file("${otaDir.absolutePath}\\version.json").writeText(versionJson, Charsets.UTF_8)
        logger.lifecycle("publishLocalOta: Published v$vName ($vCode) to ${otaDir.absolutePath}")
    }
}

tasks.matching { it.name == "assembleDebug" }.configureEach {
    finalizedBy(publishLocalOta)
}

dependencies {
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.9.0")
    implementation("androidx.activity:activity-compose:1.10.1")

    implementation(platform("androidx.compose:compose-bom:2025.05.00"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")

    implementation("androidx.glance:glance-appwidget:1.1.1")
    implementation("androidx.glance:glance-material3:1.1.1")

    implementation("androidx.work:work-runtime-ktx:2.10.1")
    implementation("androidx.datastore:datastore-preferences:1.1.7")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.8.1")

    debugImplementation("androidx.compose.ui:ui-tooling")
}
