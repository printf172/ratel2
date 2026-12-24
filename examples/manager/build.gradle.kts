plugins {
    id("com.android.application")
}

// ratel manager app（1.x ratelmanager 的轻量版）：扫描带 com.ratel.managed meta-data 的
// 受管应用，经 <pkg>.ratel.control provider 做一机多号/环境模型控制。
android {
    namespace = "com.ratel.manager"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.ratel.manager"
        minSdk = 29
        targetSdk = 35
        versionCode = 1
        versionName = "1.0"
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}
