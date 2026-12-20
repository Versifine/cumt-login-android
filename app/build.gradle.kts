import java.util.Properties

plugins {
    id("com.android.application")
}

// 发布签名配置从根目录 keystore.properties 读取（已被 .gitignore 忽略，不提交到仓库）。
val keystorePropertiesFile = rootProject.file("keystore.properties")
val keystoreProperties = Properties().apply {
    if (keystorePropertiesFile.exists()) {
        keystorePropertiesFile.inputStream().use { load(it) }
    }
}

android {
    namespace = "com.versi.cumtlogin"
    compileSdk = 37
    compileSdkMinor = 2

    defaultConfig {
        applicationId = "com.versi.cumtlogin"
        minSdk = 26
        // 保持 targetSdk 36：Android 17 (targetSdk 37) 访问局域网 10.2.5.251 会受 ACCESS_LOCAL_NETWORK 限制。
        targetSdk = 36
        versionCode = 1
        versionName = "1.0.0"
    }

    buildFeatures {
        buildConfig = true
    }

    lint {
        disable.add("OldTargetApi")
        disable.add("AndroidGradlePluginVersion")
        disable.add("ObsoleteSdkInt")
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    signingConfigs {
        if (keystorePropertiesFile.exists()) {
            create("release") {
                storeFile = rootProject.file(keystoreProperties.getProperty("storeFile"))
                storePassword = keystoreProperties.getProperty("storePassword")
                keyAlias = keystoreProperties.getProperty("keyAlias")
                keyPassword = keystoreProperties.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
            if (keystorePropertiesFile.exists()) {
                signingConfig = signingConfigs.getByName("release")
            }
        }
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.19.1")
    implementation("androidx.activity:activity-ktx:1.13.0")

    testImplementation("junit:junit:4.13.2")
}
