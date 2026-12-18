plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "app.shadowamp"
    compileSdk = 36

    defaultConfig {
        applicationId = "app.shadowamp"
        minSdk = 26
        targetSdk = 36
        // Every GitHub build gets its own, higher version number, so the phone always installs it as an update.
        val build = System.getenv("GITHUB_RUN_NUMBER")?.toIntOrNull() ?: 3
        versionCode = 100 + build
        versionName = "1.3 (build $build)"
    }

    // Phone and watch share the app ID and key, so the phone can send settings to the watch.
    flavorDimensions += "device"
    productFlavors {
        create("phone") {
            dimension = "device"
            buildConfigField("boolean", "IS_WATCH", "false")
        }
        create("watch") {
            dimension = "device"
            minSdk = 30
            buildConfigField("boolean", "IS_WATCH", "true")
        }
    }

    // One fixed key, so each new build installs over the last one.
    signingConfigs {
        create("shadow") {
            storeFile = file("shadowamp.jks")
            storePassword = "shadowamp123"
            keyAlias = "shadowamp"
            keyPassword = "shadowamp123"
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("shadow")
        }
        debug {
            signingConfig = signingConfigs.getByName("shadow")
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
            excludes += listOf("META-INF/versions/9/OSGI-INF/MANIFEST.MF", "META-INF/DEPENDENCIES")
        }
    }
    testOptions {
        unitTests.isReturnDefaultValues = true
    }
    lint {
        checkReleaseBuilds = false
        abortOnError = false
    }
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2024.12.01")
    implementation(composeBom)
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.media3:media3-exoplayer:1.5.1")
    implementation("androidx.media3:media3-session:1.5.1")
    implementation("androidx.media3:media3-datasource-okhttp:1.5.1")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("com.google.android.gms:play-services-wearable:19.0.0")
    // SMB (Windows file sharing) for personal servers
    implementation("eu.agno3.jcifs:jcifs-ng:2.1.10")
    testImplementation("junit:junit:4.13.2")
}
