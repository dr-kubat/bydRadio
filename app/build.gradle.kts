plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "kg.carradio"
    compileSdk = 34

    defaultConfig {
        applicationId = "kg.carradio"
        minSdk = 26
        targetSdk = 34
        // Номер версии подставляет GitHub Actions (номер сборки)
        val vc = (System.getenv("VERSION_CODE") ?: "1").toInt()
        versionCode = vc
        versionName = "1.$vc"
    }

    // Один постоянный ключ: новые версии APK ставятся поверх старых без удаления станций.
    // Сам ключ хранится в секрете GitHub KEYSTORE_B64 и кладётся сюда при сборке.
    signingConfigs {
        create("shared") {
            storeFile = file("carradio.jks")
            storePassword = "carradio"
            keyAlias = "carradio"
            keyPassword = "carradio"
        }
    }

    buildTypes {
        getByName("debug") {
            signingConfig = signingConfigs.getByName("shared")
        }
        getByName("release") {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("shared")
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
        buildConfig = true
    }
    lint {
        checkReleaseBuilds = false
        abortOnError = false
    }
}

dependencies {
    val media3 = "1.4.1"
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("androidx.activity:activity-ktx:1.9.2")
    implementation("androidx.recyclerview:recyclerview:1.3.2")
    implementation("androidx.viewpager2:viewpager2:1.1.0")
    implementation("com.google.android.material:material:1.12.0")
    implementation("androidx.media3:media3-exoplayer:$media3")
    implementation("androidx.media3:media3-exoplayer-hls:$media3")
    implementation("androidx.media3:media3-session:$media3")
    implementation("com.google.guava:guava:33.2.1-android")
}
