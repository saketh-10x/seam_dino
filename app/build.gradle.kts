import java.util.Properties
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// Shared with tools/build-apk.sh so both builds produce the same app identity.
val versions = Properties().apply { file("version.properties").inputStream().use { load(it) } }

// Optional release keystore, kept out of git: keystore.properties next to this file with
// storeFile, storePassword, keyAlias, keyPassword. Without it, release builds use the debug key.
val keystoreProps = rootProject.file("keystore.properties").takeIf { it.exists() }?.let { f ->
    Properties().apply { f.inputStream().use { load(it) } }
}

android {
    namespace = "com.saketh.liftfuel"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.saketh.liftfuel"
        minSdk = versions.getProperty("MIN_SDK").toInt()
        targetSdk = versions.getProperty("TARGET_SDK").toInt()
        versionCode = versions.getProperty("VERSION_CODE").toInt()
        versionName = versions.getProperty("VERSION_NAME")
    }

    signingConfigs {
        if (keystoreProps != null) {
            create("release") {
                storeFile = rootProject.file(keystoreProps.getProperty("storeFile"))
                storePassword = keystoreProps.getProperty("storePassword")
                keyAlias = keystoreProps.getProperty("keyAlias")
                keyPassword = keystoreProps.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        release {
            // Tiny app, no third-party code: nothing worth shrinking, and no R8 surprises.
            isMinifyEnabled = false
            signingConfig = signingConfigs.findByName("release") ?: signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    lint {
        // SMS permissions and USE_EXACT_ALARM are Play Store policy findings; this app is sideloaded.
        // Lint still runs with `./gradlew lint`; it just never blocks a build.
        checkReleaseBuilds = false
        abortOnError = false
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

dependencies {
    testImplementation("junit:junit:4.13.2")
}
