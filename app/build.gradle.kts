import java.io.File

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// Version : la CI pose PRISME_VERSION_CODE (100 + numéro de run, croissant) et PRISME_VERSION_NAME (« 1.0.<run> ») ;
// en local, 1 et « 1.0.dev ». Signature : la clé de release vient de l'environnement (secrets GitHub, ou signing.env
// hors dépôt en local) ; sans elle, la clé de débogage (une APK de débogage ne met jamais à jour l'APK publiée).
val vCode = (System.getenv("PRISME_VERSION_CODE") ?: "1").toInt()
val vName = System.getenv("PRISME_VERSION_NAME") ?: "1.0.dev"
val ksPath = System.getenv("PRISME_KEYSTORE")
val hasRelease = !ksPath.isNullOrBlank() && File(ksPath).isFile

// Firebase (les notifications) : app/google-services.json, HORS dépôt (secret GitHub FIREBASE_JSON_B64 en CI). On n'en lit
// que les quatre identifiants publics du client Android, sans le plugin Google Services. Absent = pas de notifications.
@Suppress("UNCHECKED_CAST")
val fb: Map<String, String> = run {
    val f = file("google-services.json")
    if (!f.isFile) return@run emptyMap()
    val j = groovy.json.JsonSlurper().parse(f) as Map<String, Any?>
    val info = j["project_info"] as Map<String, Any?>
    val client = (j["client"] as List<Map<String, Any?>>).first {
        ((it["client_info"] as Map<String, Any?>)["android_client_info"] as Map<String, Any?>)["package_name"] == "fr.hadrienrose.prisme"
    }
    mapOf(
        "project" to info["project_id"] as String,
        "sender" to info["project_number"] as String,
        "app" to (client["client_info"] as Map<String, Any?>)["mobilesdk_app_id"] as String,
        "key" to ((client["api_key"] as List<Map<String, Any?>>).first()["current_key"] as String),
    )
}

android {
    namespace = "fr.hadrienrose.prisme"
    compileSdk = 35

    defaultConfig {
        applicationId = "fr.hadrienrose.prisme"
        minSdk = 29
        targetSdk = 35
        versionCode = vCode
        versionName = vName
        buildConfigField("String", "SITE", "\"https://chat.hadrien-rose.com\"")
        buildConfigField("String", "UPDATE_JSON", "\"https://github.com/hadrien-rose/prisme-android/releases/latest/download/version.json\"")
        buildConfigField("String", "FB_PROJECT", "\"" + (fb["project"] ?: "") + "\"")
        buildConfigField("String", "FB_SENDER", "\"" + (fb["sender"] ?: "") + "\"")
        buildConfigField("String", "FB_APP", "\"" + (fb["app"] ?: "") + "\"")
        buildConfigField("String", "FB_KEY", "\"" + (fb["key"] ?: "") + "\"")
    }

    signingConfigs {
        if (hasRelease) {
            create("release") {
                storeFile = File(ksPath!!)
                storePassword = System.getenv("PRISME_KEYSTORE_PASS")
                keyAlias = System.getenv("PRISME_KEY_ALIAS") ?: "prisme"
                keyPassword = System.getenv("PRISME_KEY_PASS")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            isDebuggable = false
            signingConfig = if (hasRelease) signingConfigs.getByName("release") else signingConfigs.getByName("debug")
        }
        debug {
            // même identifiant que la release : le client Firebase est enregistré pour fr.hadrienrose.prisme
            versionNameSuffix = "-debug"
        }
    }

    buildFeatures { buildConfig = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    lint { abortOnError = false }
}

dependencies {
    implementation(platform("com.google.firebase:firebase-bom:33.7.0"))
    implementation("com.google.firebase:firebase-messaging")
    testImplementation("junit:junit:4.13.2")
}
