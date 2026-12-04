plugins {
    id("com.android.application")
}

// « Coloriage » : appli d'essai du banc, jamais publiée. Toujours la même sur tous les Android (5.0 → 17) :
// l'enfant l'ouvre au doigt depuis l'accueil et la protection doit la recouvrir (couvre-feu, temps fini…).
// Avant (revue du 04/12/2026) : le banc prenait une appli de Google (Agenda, Calculatrice…), qui plantait sur
// certaines images (Agenda de la tablette Android 13). Aucune dépendance : rien qui puisse planter.
android {
    namespace = "fr.paul.banc.essai"
    compileSdk = 34

    defaultConfig {
        applicationId = "fr.paul.banc.essai"
        minSdk = 21
        targetSdk = 34
        versionCode = 1
        versionName = "1.0"
    }
    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("debug")   // jamais publiée : clé de debug du runner
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    lint { abortOnError = false; checkReleaseBuilds = false }   // appli du banc : pas d'analyse lint à la compilation
}
