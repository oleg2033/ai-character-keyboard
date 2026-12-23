plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "org.pocketworkstation.pckeyboard"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.aicharacter.keyboard"
        minSdk = 26
        targetSdk = 34
        versionCode = 3
        versionName = "1.1-hk"

        // Только 32-битная ARM: других ABI в APK быть не должно.
        ndk {
            abiFilters += listOf("armeabi-v7a")
        }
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

    kotlinOptions {
        jvmTarget = "17"
    }

    packaging {
        jniLibs {
            excludes += listOf("**/arm64-v8a/**", "**/x86/**", "**/x86_64/**", "**/mips/**", "**/mips64/**")
        }
    }
}

dependencies {
    implementation("org.jetbrains.kotlin:kotlin-stdlib:1.9.24")
    implementation(fileTree(mapOf("dir" to "libs", "include" to listOf("*.jar"))))
}
