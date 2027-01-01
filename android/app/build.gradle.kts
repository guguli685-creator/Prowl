plugins {
    id("com.android.application")
    // The Flutter Gradle Plugin must be applied after the Android and Kotlin Gradle plugins.
    id("dev.flutter.flutter-gradle-plugin")
}

android {
    namespace = "com.jamie.prowl"
    compileSdk = flutter.compileSdkVersion
    ndkVersion = flutter.ndkVersion

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    defaultConfig {
        applicationId = "com.jamie.prowl"
        minSdk = 29
        targetSdk = flutter.targetSdkVersion
        versionCode = flutter.versionCode
        versionName = flutter.versionName
        // libbox 只编了 arm64
        ndk {
            abiFilters += "arm64-v8a"
        }
    }

    // 渠道 flavor：prod 正式版 / test 独立测试版并存隔离
    // （包名 .test、桌面名 Prowl 测试、版本后缀 -test；
    // 数据/VPN 授权/FileProvider 随包名天然隔离，
    // 深链与小部件动作在构建时按 flavor 改写）
    flavorDimensions += "channel"
    productFlavors {
        create("prod") {
            dimension = "channel"
            isDefault = true
        }
        create("test") {
            dimension = "channel"
            applicationIdSuffix = ".test"
            // 测试版独立版本线，正式版 version 不动
            versionName = "1.16-test"
            versionCode = 116
        }
    }

    signingConfigs {
        create("release") {
            // 与旧 Java 版同一 debug.keystore，覆盖安装保留数据
            storeFile = file("debug.keystore")
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
    }

    buildTypes {
        release {
            signingConfig = signingConfigs.getByName("release")
        }
        debug {
            signingConfig = signingConfigs.getByName("release")
        }
    }
}

kotlin {
    compilerOptions {
        jvmTarget = org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17
    }
}

flutter {
    source = "../.."
}

dependencies {
    // 官方 sing-box libbox（自编 v1.14.11），与旧版同一 AAR
    implementation(files("libs/libbox.aar"))
}
