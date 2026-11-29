plugins {
    alias(libs.plugins.android.application)
    id("local.stringfog")
}

kotlin {
    compilerOptions.freeCompilerArgs.add("-Xstring-concat=inline")
}

stringVault {
    enable.set(true)
    packages.set(listOf("com.example.comicontrol"))
    mode.set(PACKED) // PACKED (compact ChaCha20 blob) or BYTECODE (inline byte[] per literal)
    includeDependencies.set(true)
    minLength.set(1)
    randomizeNames.set(true)
}

android {
    namespace = "com.example.comicontrol"
    compileSdk {
        version = release(37)
    }

    defaultConfig {
        applicationId = "com.example.comicontrol"
        minSdk = 24
        targetSdk = 37
        versionCode = 1
        versionName = "1.0"
        multiDexEnabled =false
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    buildTypes {
        release {
            optimization {
                enable = true
            }
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
}

dependencies {
    implementation(libs.appcompat)
    implementation(libs.material)
    testImplementation(libs.junit)
    androidTestImplementation(libs.espresso.core)
    androidTestImplementation(libs.ext.junit)
}