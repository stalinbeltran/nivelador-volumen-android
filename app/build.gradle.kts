plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

// La APK que se instala en el teléfono se firma SIEMPRE con la misma clave.
// Si cambia la clave, Android no deja instalar la nueva versión encima de la
// anterior: hay que desinstalar y se pierden los ajustes. Por eso la firma no
// cae nunca, en silencio, a la clave de depuración de la máquina que compila.
val variablesDeFirma = listOf("NIV_KEYSTORE_FILE", "NIV_KEYSTORE_PASSWORD")
val faltanDeFirma = variablesDeFirma.filter { System.getenv(it).isNullOrBlank() }

// Android exige que el versionCode crezca para instalar encima. En GitHub
// Actions es 100 + número de corrida. Mientras el CI no esté activo, las Releases
// se compilan a mano con la misma clave y NIV_VERSION_CODE < 100 (v0.1.1, v0.1.2…),
// así que cualquier APK del CI las supera. Sin nada, 1.
val corrida = System.getenv("GITHUB_RUN_NUMBER")?.toIntOrNull()?.let { 100 + it }
    ?: System.getenv("NIV_VERSION_CODE")?.toIntOrNull()
    ?: 1

android {
    namespace = "io.github.stalinbeltran.nivelador"
    compileSdk = 36

    defaultConfig {
        applicationId = "io.github.stalinbeltran.nivelador"
        minSdk = 28 // DynamicsProcessing y getStreamVolumeDb
        targetSdk = 36
        versionCode = corrida
        versionName = "0.4.$corrida" // el tag de la Release es v<versionName> (el CI lo lee de la APK)
    }

    signingConfigs {
        if (faltanDeFirma.isEmpty()) {
            create("fija") {
                storeFile = file(System.getenv("NIV_KEYSTORE_FILE"))
                storePassword = System.getenv("NIV_KEYSTORE_PASSWORD")
                keyAlias = System.getenv("NIV_KEY_ALIAS") ?: "nivelador"
                keyPassword = System.getenv("NIV_KEYSTORE_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            if (faltanDeFirma.isEmpty()) signingConfig = signingConfigs.getByName("fija")
        }
    }

    buildFeatures {
        compose = true
    }

    testOptions { unitTests.isIncludeAndroidResources = true }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

kotlin {
    jvmToolchain(17)
}

// Versiones de 2025, no las últimas: las de finales de 2026 pueden exigir
// compileSdk 37 y AGP 9, que este proyecto no usa todavía.
dependencies {
    implementation(platform("androidx.compose:compose-bom:2025.10.01"))
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.activity:activity-compose:1.11.0")
    implementation("androidx.core:core-ktx:1.17.0")
    implementation("androidx.datastore:datastore-preferences:1.1.7")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
    testImplementation("junit:junit:4.13.2")
    // Un Android simulado en la JVM: prueba el servicio de verdad (ServicioRegistroTest).
    testImplementation("org.robolectric:robolectric:4.16")
    testImplementation("androidx.test:core:1.7.0")
}

// R2: sin la clave fija, una release se NIEGA antes de empezar y dice qué falta,
// en vez de salir verde con una APK que no se instala encima de la anterior.
val comprobarFirma by tasks.registering {
    doLast {
        if (faltanDeFirma.isNotEmpty()) {
            throw GradleException(
                "No firmo la release: faltan ${faltanDeFirma.joinToString(", ")}. " +
                    "La APK para el teléfono la compila GitHub Actions con la clave fija; " +
                    "en local usa assembleDebug (NO la instales en el teléfono)."
            )
        }
    }
}
tasks.matching { it.name == "preReleaseBuild" }.configureEach { dependsOn(comprobarFirma) }
