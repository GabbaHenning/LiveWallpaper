plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

// Optionale Release-Signatur. Die Werte stehen in ~/.gradle/gradle.properties
// oder in einer lokalen gradle.properties, NICHT im Repository.
val releaseKeystore = providers.gradleProperty("rekorderKeystore").orNull

android {
    namespace = "app.rekorder"
    compileSdk = 35

    defaultConfig {
        applicationId = "app.rekorder"
        minSdk = 26
        targetSdk = 35
        versionCode = 1
        versionName = "1.0"
    }

    signingConfigs {
        if (releaseKeystore != null) {
            create("release") {
                storeFile = file(releaseKeystore)
                storePassword = providers.gradleProperty("rekorderStorePassword").get()
                keyAlias = providers.gradleProperty("rekorderKeyAlias").get()
                keyPassword = providers.gradleProperty("rekorderKeyPassword").get()
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            // Ohne eigenen Schlüssel wird mit dem Debug-Schlüssel signiert (nur zum Testen).
            signingConfig = signingConfigs.findByName("release") ?: signingConfigs.getByName("debug")
        }
    }

    buildFeatures {
        compose = true
    }

    packaging {
        resources {
            // BouncyCastle-JARs (bcpkix/bcutil/bcprov) sind Multi-Release-JARs; die OSGi-Manifeste
            // unter META-INF/versions/9 kollidieren sonst beim mergeDebugJavaResource.
            excludes += "META-INF/versions/9/OSGI-INF/MANIFEST.MF"
            excludes += "META-INF/versions/11/OSGI-INF/MANIFEST.MF"
            // Alle BouncyCastle-JARs liefern dieselbe LICENSE.md; sonst scheitert mergeDebugJavaResource.
            excludes += "META-INF/LICENSE.md"
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }
}

dependencies {
    implementation(project(":dsp"))
    implementation(project(":conference"))

    // QR-Code: Anzeige + Scan (Kamera) für den Konferenz-Beitritt
    implementation("com.google.zxing:core:3.5.3")

    // Kamera nur für den QR-Scan (ConferenceHub → QrScanScreen); Versionen direkt gepinnt (camera-bom ist lückenhaft)
    implementation("androidx.camera:camera-core:1.4.1")
    implementation("androidx.camera:camera-camera2:1.4.1")
    implementation("androidx.camera:camera-lifecycle:1.4.1")
    implementation("androidx.camera:camera-view:1.4.1")

    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("androidx.navigation:navigation-compose:2.8.5")

    implementation(platform("androidx.compose:compose-bom:2024.12.01"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.material3:material3")
}
