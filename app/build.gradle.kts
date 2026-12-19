plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.kotlin.plugin.serialization")
}

val ciRunNumber = System.getenv("GITHUB_RUN_NUMBER")?.toIntOrNull() ?: 7
val githubRepo = (System.getenv("GITHUB_REPOSITORY") ?: "")
    .trim()
    .replace("\"", "")

android {
    namespace = "org.cuesync.app"
    compileSdk = 35

    defaultConfig {
        applicationId = "org.cuesync.app"
        minSdk = 26
        targetSdk = 35
        versionCode = ciRunNumber
        versionName = "0.7.0-stage7"

        buildConfigField("String", "GITHUB_REPO", "\"$githubRepo\"")

        vectorDrawables {
            useSupportLibrary = true
        }
    }

    signingConfigs {
        create("release") {
            val ksFile = file("release.jks")
            if (ksFile.exists()) {
                storeFile = ksFile
                storePassword = System.getenv("KEYSTORE_PASSWORD") ?: ""
                keyAlias = System.getenv("KEY_ALIAS") ?: ""
                keyPassword = System.getenv("KEY_PASSWORD") ?: ""
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            val ksExists = file("release.jks").exists()
            val hasStorePw = !System.getenv("KEYSTORE_PASSWORD").isNullOrBlank()
            val hasAlias = !System.getenv("KEY_ALIAS").isNullOrBlank()
            val hasKeyPw = !System.getenv("KEY_PASSWORD").isNullOrBlank()
            val hasReleaseKey = ksExists && hasStorePw && hasAlias && hasKeyPw

            println(
                "CueSync signing check -> jks=$ksExists, storePw=$hasStorePw, " +
                    "alias=$hasAlias, keyPw=$hasKeyPw => mode=${if (hasReleaseKey) "RELEASE" else "DEBUG_FALLBACK"}"
            )

            signingConfig = if (hasReleaseKey) {
                signingConfigs.getByName("release")
            } else {
                signingConfigs.getByName("debug")
            }
        }
        debug {
            isMinifyEnabled = false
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
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2024.12.01")
    implementation(composeBom)

    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.activity:activity-compose:1.9.3")

    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")

    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.7.3")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")

    // Zero-GMS networking (WebSocket + streaming HTTPS media + in-app updater) & QR generation
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("com.google.zxing:core:3.5.3")
}
