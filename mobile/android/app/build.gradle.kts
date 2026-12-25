import java.util.Properties

plugins {
    id("com.android.application")
    // The Flutter Gradle Plugin must be applied after the Android and Kotlin Gradle plugins.
    id("dev.flutter.flutter-gradle-plugin")
}

// Release signing comes from android/key.properties, which is never committed (see DEVELOPMENT.md).
val signing = Properties().apply {
    val file = rootProject.file("key.properties")
    if (file.exists()) file.inputStream().use { load(it) }
}
// The website whose /q/ and /r/ links open the customer app, e.g. -PappLinkHost=order.example.in
val appLinkHost: String = (project.findProperty("appLinkHost") as String?) ?: "localhost"

android {
    namespace = "com.platform.platform_mobile"
    compileSdk = flutter.compileSdkVersion
    ndkVersion = flutter.ndkVersion

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    defaultConfig {
        applicationId = "com.platform.platform_mobile"
        // The camera scanner needs Android 7.
        minSdk = maxOf(flutter.minSdkVersion, 24)
        targetSdk = flutter.targetSdkVersion
        // Uses the version code from pubspec.yaml. When using split APKs, 1000 * ABI_VERSION
        // is added automatically by Flutter. (https://developer.android.com/studio/build/configure-apk-splits#configure-APK-versions)
        // You can force using the value of versionCode by specifying the `-P force-version-code-ignoring-abi=true`
        // flag during build.
        versionCode = flutter.versionCode
        versionName = flutter.versionName
    }

    // Two apps from one project: flutter build appbundle --flavor customer -t lib/main_customer.dart
    flavorDimensions += "app"
    productFlavors {
        create("customer") {
            dimension = "app"
            applicationId = "com.platform.customer"
            resValue("string", "app_name", "Restaurant")
            manifestPlaceholders["appLinkHost"] = appLinkHost
            manifestPlaceholders["linksEnabled"] = "true"
        }
        create("staff") {
            dimension = "app"
            applicationId = "com.platform.staff"
            resValue("string", "app_name", "Restaurant staff")
            manifestPlaceholders["appLinkHost"] = appLinkHost
            manifestPlaceholders["linksEnabled"] = "false"
        }
    }

    signingConfigs {
        create("release") {
            if (signing.isNotEmpty()) {
                storeFile = file(signing.getProperty("storeFile"))
                storePassword = signing.getProperty("storePassword")
                keyAlias = signing.getProperty("keyAlias")
                keyPassword = signing.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        release {
            // Without key.properties a release build stops here rather than signing with a debug key the stores refuse.
            signingConfig = if (signing.isNotEmpty()) signingConfigs.getByName("release") else null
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
