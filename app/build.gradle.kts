plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

val platformKeystore = rootProject.file("keys/platform.jks")

android {
    namespace = "com.viewer360.app"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.viewer360.app"
        minSdk = 26
        // Sideloaded onto head units running Android 8 to 12; nothing here needs newer behaviour.
        targetSdk = 30
        versionCode = 15
        versionName = "0.10.0"
    }

    signingConfigs {
        if (platformKeystore.exists()) create("platform") {
            storeFile = platformKeystore
            storePassword = "android"
            keyAlias = "platform"
            keyPassword = "android"
        }
    }

    flavorDimensions += "access"
    productFlavors {
        // Ordinary app: phones, tablets and head units that let apps open the camera.
        create("standalone") {
            dimension = "access"
            signingConfig = signingConfigs.getByName("debug")
        }
        // Same rights as the vendor app (android.uid.system); see scripts/platform-key.sh.
        create("system") {
            dimension = "access"
            applicationIdSuffix = ".system"
            signingConfig = signingConfigs.findByName("platform")
        }
    }

    buildTypes {
        // Flavor signing only applies where the build type does not bring its own.
        debug { signingConfig = null }
        release { isMinifyEnabled = false }
    }

    buildFeatures {
        aidl = true
        buildConfig = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }

    lint {
        // Sideload only, see targetSdk.
        disable += setOf("ExpiredTargetSdkVersion", "OldTargetApi")
        abortOnError = true
    }
}

dependencies {
    implementation(project(":core"))
}

// Puts the installable APKs where they are easy to find: build/360viewer-<flavor>.apk
val collectApks by tasks.registering(Copy::class) {
    from(layout.buildDirectory.dir("outputs/apk")) {
        // Without the platform key the "system" flavor comes out unsigned, which cannot be installed.
        include("*/release/app-*-release.apk")
    }
    eachFile { path = name.replace(Regex("app-(.*)-release"), "360viewer-$1") }
    includeEmptyDirs = false
    into(rootProject.layout.projectDirectory.dir("build"))
    mustRunAfter("packageStandaloneRelease", "packageSystemRelease")
}
tasks.matching { it.name == "assembleRelease" }.configureEach { finalizedBy(collectApks) }
