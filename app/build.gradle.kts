plugins { id("com.android.application") }

// En GitHub Actions cada compilación recibe un número mayor: así el móvil la acepta como actualización
val build = (System.getenv("GITHUB_RUN_NUMBER") ?: "2").toInt()

android {
    namespace = "com.russofranco.frmacro"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.russofranco.frmacro"
        minSdk = 30
        targetSdk = 36
        versionCode = build
        versionName = "1.1.$build"
    }

    // La clave no está en el repositorio: GitHub Actions la toma de los secretos (ver .github/workflows/apk.yml)
    val keystore = System.getenv("KEYSTORE")
    if (keystore != null) signingConfigs.create("frmacro") {
        storeFile = file(keystore)
        storePassword = System.getenv("KEYSTORE_PASSWORD")
        keyAlias = System.getenv("KEY_ALIAS")
        keyPassword = System.getenv("KEY_PASSWORD")
    }

    buildTypes {
        release {
            signingConfig = signingConfigs.findByName("frmacro") ?: signingConfigs["debug"]
            isMinifyEnabled = false
            ndk { abiFilters += "arm64-v8a" }
        }
        debug {
            ndk { abiFilters += listOf("arm64-v8a", "x86_64") }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    testOptions { unitTests.isReturnDefaultValues = true }
    lint {
        abortOnError = true
        checkReleaseBuilds = false
        disable += "ThreadConstraint" // Falso positivo: esos métodos ya pasan solos al hilo principal
    }
}

dependencies {
    // Reconocimiento en el propio móvil: las imágenes no salen del dispositivo
    implementation("com.google.mlkit:text-recognition:16.0.1")
    implementation("com.google.mlkit:barcode-scanning:17.3.0")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
}
