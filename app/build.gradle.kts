plugins {
    id("com.android.application")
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

    buildTypes {
        release {
            isMinifyEnabled = false
        }
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.19.1")
    implementation("androidx.activity:activity-ktx:1.13.0")

    testImplementation("junit:junit:4.13.2")
}
