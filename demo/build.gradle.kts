// App mínima con páginas de ejemplo para las pruebas en emulador. No se publica.
plugins { id("com.android.application") }

android {
    namespace = "demo"
    compileSdk = 36
    defaultConfig {
        applicationId = "demo.page"
        minSdk = 30
        targetSdk = 36
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}
