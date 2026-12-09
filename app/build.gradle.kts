plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

// The cloud build passes -PFEED_URL automatically. You can also change it later inside the app (Settings).
val feedUrl = (project.findProperty("FEED_URL") as String?)
    ?: "https://raw.githubusercontent.com/YOUR_USER/YOUR_REPO/main/docs/feed.json"
// Reuses the same YOUTUBE_API_KEY secret the collector already has, so Profiles can call the
// YouTube Data API directly from the phone without a second key to manage.
val youtubeApiKey = (project.findProperty("YOUTUBE_API_KEY") as String?) ?: ""

android {
    namespace = "app.trendwatch"
    compileSdk = 35
    defaultConfig {
        applicationId = "app.trendwatch"
        minSdk = 26
        targetSdk = 35
        versionCode = 3
        versionName = "1.2"
        buildConfigField("String", "FEED_URL", "\"$feedUrl\"")
        buildConfigField("String", "HARVEST_MAILBOX_EMAIL", "\"ashketchuptheaitrainer@gmail.com\"")
        buildConfigField("String", "YOUTUBE_API_KEY", "\"$youtubeApiKey\"")
    }
    signingConfigs {
        create("fixed") {
            storeFile = file("debug.keystore")
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
    }
    buildTypes {
        debug { signingConfig = signingConfigs.getByName("fixed") }
    }
    buildFeatures { compose = true; buildConfig = true }
    packaging {
        resources {
            excludes += "/META-INF/NOTICE.md"
            excludes += "/META-INF/LICENSE.md"
            excludes += "/META-INF/NOTICE"
            excludes += "/META-INF/LICENSE"
            excludes += "/META-INF/DEPENDENCIES"
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}

dependencies {
    implementation(platform("androidx.compose:compose-bom:2024.10.01"))
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")
    implementation("androidx.work:work-runtime-ktx:2.9.1")
    implementation("io.coil-kt:coil-compose:2.7.0")
    implementation("androidx.documentfile:documentfile:1.0.1")

    // Reading Harvest's emails (IMAP)
    implementation("com.sun.mail:android-mail:1.6.7")
    implementation("com.sun.mail:android-activation:1.6.7")
}
