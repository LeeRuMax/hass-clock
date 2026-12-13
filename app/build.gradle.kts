import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

// Optional out-of-repo defaults file for private testing builds (NEVER committed to git).
// Pass: -PhassClockDefaultsFile=/path/to/local-defaults.properties
// Public builds omit this property so all defaults stay empty "".
val localDefaults = Properties().apply {
    val path = providers.gradleProperty("hassClockDefaultsFile").orNull
    if (!path.isNullOrBlank()) {
        val f = file(path)
        if (f.exists()) f.inputStream().use { load(it) }
    }
}

fun defaultField(key: String): String {
    val raw = localDefaults.getProperty(key, "")
    val escaped = raw.replace("\\", "\\\\").replace("\"", "\\\"")
    return "\"$escaped\""
}

android {
    namespace = "io.github.leerumax.hassclock"
    compileSdk = 36

    defaultConfig {
        applicationId = "io.github.leerumax.hassclock"
        // Backport: Android 5.1 Lollipop MR1 (API 22). See BACKPORT-API22.md.
        minSdk = 22
        targetSdk = 35
        versionCode = 20
        versionName = "0.8.1-api22"

        buildConfigField("String", "DEFAULT_HA_URL", defaultField("haUrl"))
        buildConfigField("String", "DEFAULT_HA_FALLBACK_URL", defaultField("haFallbackUrl"))
        buildConfigField("String", "DEFAULT_HA_EXTERNAL_URL", defaultField("haExternalUrl"))
        buildConfigField("String", "DEFAULT_HA_TOKEN", defaultField("haToken"))
        buildConfigField("String", "DEFAULT_SPOTIFY_CLIENT_ID", defaultField("spotifyClientId"))
        buildConfigField("String", "DEFAULT_VOICE_WEBHOOK_URL", defaultField("voiceWebhookUrl"))
        buildConfigField("String", "DEFAULT_VOICE_WEBHOOK_FALLBACK_URL", defaultField("voiceWebhookFallbackUrl"))
        buildConfigField("String", "DEFAULT_VOICE_WEBHOOK_HEADER", defaultField("voiceWebhookHeader"))
        buildConfigField("String", "DEFAULT_VOICE_WEBHOOK_KEY", defaultField("voiceWebhookKey"))
    }

    val keystore = providers.gradleProperty("hassClockKeystore").orNull
    signingConfigs {
        if (keystore != null) create("releaseSign") {
            val password = file(providers.gradleProperty("hassClockPasswordFile").get()).readText().trim()
            storeFile = file(keystore)
            storePassword = password
            keyAlias = "hassclock"
            keyPassword = password
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName(if (keystore != null) "releaseSign" else "debug")
        }
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    bundle {
        language {
            // Keep all 5 languages in the base APK so the in-app Language picker works
            // immediately on Google Play installs without Play Core dynamic downloads.
            enableSplit = false
        }
    }

    compileOptions {
        // java.time (LocalDate, ZonedDateTime, DateTimeFormatter…) only exists from API 26:
        // core library desugaring backports it to API 22.
        isCoreLibraryDesugaringEnabled = true
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
    lint {
        checkReleaseBuilds = false
        abortOnError = false
    }
    testOptions {
        unitTests {
            isIncludeAndroidResources = true
        }
    }
}

tasks.withType<Test> {
    maxHeapSize = "1200m"
}

dependencies {
    implementation(platform("androidx.compose:compose-bom:2024.12.01"))
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material:material-icons-core")
    implementation("androidx.activity:activity-compose:1.9.3")

    coreLibraryDesugaring("com.android.tools:desugar_jdk_libs:2.1.4")

    // Backport API 22: radio/stream playback below Android 7 (compat/LegacyStreamPlayer.kt).
    implementation("androidx.media3:media3-exoplayer:1.5.1")
    implementation("androidx.media3:media3-exoplayer-hls:1.5.1")
    implementation("androidx.media3:media3-datasource-okhttp:1.5.1")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    // Now-playing card: station logos are often SVG (media/ArtworkLoader.kt)
    implementation("com.caverock:androidsvg-aar:1.4")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
}
