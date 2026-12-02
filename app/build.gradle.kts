plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

val buildNumber = (System.getenv("GITHUB_RUN_NUMBER") ?: "1").toInt()

android {
    namespace = "com.theprobyte.vault"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.theprobyte.vault"
        minSdk = 33
        targetSdk = 35
        versionCode = buildNumber
        versionName = "0.1.$buildNumber"
    }

    // Gradle never sees the signing key: CI builds this unsigned, then signs it in a separate job
    // with the key from repo secrets (see .github/workflows/build.yml).

    buildTypes {
        release {
            isMinifyEnabled = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
    lint {
        abortOnError = false
        checkReleaseBuilds = false
    }
    packaging {
        resources.excludes += setOf("META-INF/versions/9/OSGI-INF/MANIFEST.MF", "META-INF/*.version")
    }
}

dependencies {
    // Argon2id, for turning the master password into a key.
    implementation("org.bouncycastle:bcprov-jdk18on:1.79")
    // Autofill suggestions as chips on the keyboard (the one piece that needs AndroidX's helper).
    implementation("androidx.autofill:autofill:1.1.0")
    // Passkeys: Android's Credential Manager provider helpers (the Play Services part is left out).
    implementation("androidx.credentials:credentials:1.3.0") {
        exclude(group = "androidx.credentials", module = "credentials-play-services-auth")
    }
    // Reading a 2FA QR code from a screenshot (offline, pure Java).
    implementation("com.google.zxing:core:3.5.3")
    // Plain JVM tests: Android's own org.json is only a stub off the phone.
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
}
