plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.robot.chat"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.robot.chat"
        minSdk = 24
        targetSdk = 35
        versionCode = 100 + (System.getenv("GITHUB_RUN_NUMBER")?.toIntOrNull() ?: 0)
        versionName = "5.2." + (System.getenv("GITHUB_RUN_NUMBER") ?: "0")
    }

    // Cùng một khóa ký cho mọi bản build, để bản mới cài đè lên bản cũ được
    signingConfigs {
        create("robo") {
            storeFile = file("robo.keystore")
            storePassword = "robochat"
            keyAlias = "robo"
            keyPassword = "robochat"
        }
    }
    buildTypes {
        getByName("debug") { signingConfig = signingConfigs.getByName("robo") }
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("robo")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    lint { abortOnError = false }
}

dependencies {
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
}
