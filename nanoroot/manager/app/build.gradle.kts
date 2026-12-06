plugins {
    id("com.android.application")
}

android {
    // IMPORTANT: namespace/applicationId below MUST exactly match
    // MANAGER_PACKAGE in ../../daemon/nanoroot_daemon.c, or the daemon
    // will never recognize this app and every ADD/REMOVE/LIST will fail
    // authentication (fails closed - app just won't work, not a security
    // issue, but worth knowing if you rename one without the other).
    namespace = "com.example.nanoroot.manager"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.example.nanoroot.manager"
        minSdk = 29
        targetSdk = 35
        versionCode = 1
        versionName = "0.1"
    }

    buildTypes {
        release {
            isMinifyEnabled = false
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    // Material 3 components + dynamic color (Material You), WebView is
    // platform SDK so needs no extra dependency.
    implementation("com.google.android.material:material:1.12.0")
    // Explicit rather than relying on material's transitive graph: needed
    // for ComponentActivity + ActivityResultLauncher (the module-zip picker).
    implementation("androidx.activity:activity:1.9.2")
    implementation("androidx.appcompat:appcompat:1.7.0")
    // WebViewCompat.addDocumentStartJavaScript - lets the kernelsu-API shim
    // run before a module's own WebUI scripts do, instead of racing them.
    implementation("androidx.webkit:webkit:1.12.1")
}
