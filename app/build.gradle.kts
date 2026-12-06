plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.svaug.livresaudio"
    compileSdk = 36   // Android 16

    defaultConfig {
        applicationId = "com.svaug.livresaudio"
        minSdk = 26          // Android 8 minimum
        targetSdk = 36   // exigé par Google Play pour toute nouvelle appli depuis le 31/08/2026
        // ⚠️ À augmenter à CHAQUE mise à jour (versionCode +1, versionName au choix)
        versionCode = 33
        versionName = "1.12.2"
    }

    // Clé de signature fixe : indispensable pour installer une mise à jour
    // par-dessus l'ancienne version sans tout désinstaller (et sans perdre la progression).
    // Pour Google Play, cette même clé sert de « clé d'importation » (upload key) :
    // Google re-signe ensuite l'appli avec SA propre clé (Play App Signing).
    signingConfigs {
        create("release") {
            storeFile = file("livresaudio.jks")
            storePassword = "livresaudio"
            keyAlias = "livresaudio"
            keyPassword = "livresaudio"
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("release")
        }
    }

    buildFeatures {
        buildConfig = true   // pour afficher la version dans « À propos »
        viewBinding = true   // accès direct aux vues des layouts (b.btnPlay, b.cover…)
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("androidx.recyclerview:recyclerview:1.3.2")
    implementation("com.google.android.material:material:1.12.0")
    // Media3 = la bibliothèque officielle de Google pour lire de l'audio :
    // - exoplayer : le moteur de lecture (MP3, M4B, AAC, FLAC, OGG…)
    // - session   : la notification, l'écran verrouillé, les boutons du casque Bluetooth
    implementation("androidx.media3:media3-exoplayer:1.4.1")
    implementation("androidx.media3:media3-session:1.4.1")
    // OkHttp : requêtes web (NAS en WebDAV, API Claude, téléchargement des couvertures)
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    // Mises à jour depuis le Play Store, directement dans l'appli (API « In-App Updates » de Google)
    implementation("com.google.android.play:app-update:2.1.0")
}
