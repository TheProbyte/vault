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

    // Vault is only ever signed with the private key from the repo's secrets. A key committed to the
    // repo would let anyone sign an update that installs over Vault and reads its data.
    fun env(name: String) = System.getenv(name)?.takeIf { it.isNotBlank() }
    val keystore = env("VAULT_KEYSTORE")?.let { file(it) }?.takeIf { it.exists() }
    signingConfigs {
        if (keystore != null) {
            create("vault") {
                storeFile = keystore
                storePassword = env("VAULT_KEYSTORE_PASSWORD")
                keyAlias = env("VAULT_KEY_ALIAS") ?: "vault"
                keyPassword = env("VAULT_KEY_PASSWORD") ?: env("VAULT_KEYSTORE_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            // Without the secret (a local build) the release is left unsigned and can't be installed.
            if (keystore != null) signingConfig = signingConfigs.getByName("vault")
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
    // Plain JVM tests: Android's own org.json is only a stub off the phone.
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
}
