import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

val localProperties = Properties().apply {
    val f = rootProject.file("local.properties")
    if (f.exists()) {
        f.inputStream().use { load(it) }
    }
}

val keystoreProperties = Properties().apply {
    val f = rootProject.file("keystore.properties")
    if (f.exists()) {
        f.inputStream().use { load(it) }
    }
}

// How the phone reaches Laravel (port 8001 must match `php artisan serve --port=8001`):
//
// 1) Emulator (default if nothing set): http://10.0.2.2:8001 — Android maps this to your dev machine.
//
// 2) Physical phone + USB debugging — simplest fixed URL: in local.properties set
//      license.api.mode=adb_reverse
//    then once per cable session run: adb reverse tcp:8001 tcp:8001
//    The app uses http://127.0.0.1:8001; the phone's localhost is forwarded to your Mac's 8001.
//
// 3) Physical phone + Wi‑Fi same LAN — set full URL (phone cannot use "localhost" for your Mac):
//      license.api.base.url=http://YOUR_MAC_LAN_IP:8001
//    Mac IP: ipconfig getifaddr en0 (or en1). Not 192.168.x.1 (usually the router).
//
// Optional override: license.api.base.url always wins if set.
val licenseApiPort = (localProperties.getProperty("license.api.port") ?: "8004").trim()
val licenseApiMode = localProperties.getProperty("license.api.mode")?.trim()?.lowercase()
val licenseJwtIss = localProperties.getProperty("license.jwt.iss")?.trim()?.trimEnd('/')
    ?: "http://155.133.27.146:88"
// Release APKs for customers always use production (ignore local dev overrides).
val productionLicenseApiBaseUrl = "https://nasiye.net/somtel"
val productionLicenseJwtIss = productionLicenseApiBaseUrl

val licenseApiBaseUrl =
    localProperties.getProperty("license.api.base.url")?.trim()?.trimEnd('/')
        ?: when (licenseApiMode) {
            "adb_reverse", "usb", "device_localhost" ->
                "http://127.0.0.1:$licenseApiPort"
            else ->
                "http://10.0.2.2:$licenseApiPort"
        }

// APK serial number (apk-serial.properties): versionName "1.<serial>", versionCode grows with it.
val apkSerial = Properties().apply {
    val f = file("apk-serial.properties"); if (f.exists()) f.inputStream().use { load(it) }
}.getProperty("serial", "3").trim().toInt()

android {
    namespace = "com.sarif.auto"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.sarif.auto"
        minSdk = 26
        targetSdk = 34
        versionCode = 100 + apkSerial
        versionName = "1.$apkSerial"
        buildConfigField("String", "LICENSE_API_BASE_URL", "\"$licenseApiBaseUrl\"")
        // Must match Laravel JWT issuer: typically APP_URL in license-server/.env (include port), e.g. http://127.0.0.1:8001
        buildConfigField("String", "LICENSE_JWT_ISS", "\"$licenseJwtIss\"")
        buildConfigField("String", "LICENSE_JWT_AUD", "\"sarif-auto\"")
        // Self-update manifest (Laravel: public/updates/latest.json). See AppUpdater.
        // Debug only: local.properties update.manifest.url=… to test against another server.
        val updateManifestUrl = localProperties.getProperty("update.manifest.url")?.trim()
            ?: "$licenseApiBaseUrl/updates/latest.json"
        buildConfigField("String", "UPDATE_MANIFEST_URL", "\"$updateManifestUrl\"")
    }

    signingConfigs {
        create("release") {
            val storeFileProp = keystoreProperties.getProperty("storeFile")
            if (storeFileProp != null) {
                storeFile = rootProject.file(storeFileProp)
                storePassword = keystoreProperties.getProperty("storePassword")
                keyAlias = keystoreProperties.getProperty("keyAlias")
                keyPassword = keystoreProperties.getProperty("keyPassword")
            }
        }
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
    }
    buildTypes {
        release {
            isMinifyEnabled = true
            signingConfig = signingConfigs.getByName("release")
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            buildConfigField("String", "LICENSE_API_BASE_URL", "\"$productionLicenseApiBaseUrl\"")
            buildConfigField("String", "LICENSE_JWT_ISS", "\"$productionLicenseJwtIss\"")
            buildConfigField("String", "LICENSE_JWT_AUD", "\"sarif-auto\"")
            buildConfigField(
                "String",
                "UPDATE_MANIFEST_URL",
                "\"$productionLicenseApiBaseUrl/updates/latest.json\""
            )
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
    buildFeatures {
        viewBinding = true
        buildConfig = true
    }
}

dependencies {
    testImplementation("junit:junit:4.13.2")
    // Real org.json on the JVM (android.jar stubs return defaults) — UssdFlowTest parses JSON.
    testImplementation("org.json:json:20231013")
    implementation("androidx.fragment:fragment-ktx:1.8.2")
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.recyclerview:recyclerview:1.3.2")
    implementation("androidx.swiperefreshlayout:swiperefreshlayout:1.1.0")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("com.google.android.material:material:1.12.0")
    implementation("androidx.constraintlayout:constraintlayout:2.2.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    implementation("androidx.security:security-crypto:1.1.0-alpha06")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
}
